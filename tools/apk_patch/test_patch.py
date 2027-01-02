#!/usr/bin/env python3
"""Tests of the APK patcher that need no Android tools: python3 tools/apk_patch/test_patch.py"""

import gzip
import io
import os
import struct
import tempfile
import unittest
import zipfile
from pathlib import Path

import apkzip
import axml
import bundle
import menu
import patch_apk

ANDROID = axml.ANDROID_NS


def manifest(utf8: bool, activities=(), has_code=None, extra=(), split="") -> bytes:
    """A small compiled manifest whose only attribute name with an id is android:name."""
    blank = axml.Manifest.__new__(axml.Manifest)
    blank.strings, blank.ids, blank.nodes, blank.utf8 = [], [], [], utf8
    blank.attribute_name("name")
    package, value = blank.string("package"), blank.string("com.example.\u0644\u0639\u0628\u0629")
    named = struct.pack("<IIIHBBI", axml.NONE, package, value, 8, 0, axml.STRING, value)
    if split:
        key, value = blank.string("split"), blank.string(split)
        named += struct.pack("<IIIHBBI", axml.NONE, key, value, 8, 0, axml.STRING, value)
    names = [blank.string(ANDROID), blank.string("manifest"), blank.string("application")]

    def element(tag, attributes=b"", count=0):
        blank.nodes.append(axml.Node(axml.START, bytearray(struct.pack(
            "<HHIIIIIHHHHHH", axml.START, 16, 36 + len(attributes), 1, axml.NONE, axml.NONE, tag, 20, 20, count, 0, 0, 0) + attributes)))

    def end(tag):
        blank.nodes.append(axml.Node(axml.END, bytearray(struct.pack("<HHIIIII", axml.END, 16, 24, 1, axml.NONE, axml.NONE, tag))))

    element(names[1], named, len(named) // 20)
    element(names[2])
    end(names[2])
    end(names[1])
    for name, attributes in [("activity", {"name": f"A{i}", **({"process": p} if p else {})}) for i, p in enumerate(activities)] + list(extra):
        blank.add_element(blank.first("manifest/application"), name, attributes)
    if has_code is not None:
        index = blank.attribute_name("hasCode")
        node = blank.nodes[blank.first("manifest/application")]
        node.data += struct.pack("<IIIHBBI", blank.string(ANDROID), index, axml.NONE, 8, 0, axml.BOOL, axml.NONE if has_code else 0)
        struct.pack_into("<I", node.data, 4, len(node.data))
        struct.pack_into("<H", node.data, 28, 1)
    return blank.pack()


class ManifestTest(unittest.TestCase):
    def test_unchanged_when_only_read(self):
        for utf8 in (True, False):
            raw = manifest(utf8, ["", ":game"])
            self.assertEqual(axml.Manifest(raw).pack(), raw)

    def test_one_provider_for_each_process(self):
        for utf8 in (True, False):
            patched, processes = patch_apk.patch_manifest(manifest(utf8, ["", ":game", ":game", ":web"]))
            self.assertEqual(processes, ["", ":game", ":web"])
            after = axml.Manifest(patched)
            providers = [p for p, path in after.elements() if path == "manifest/application/provider"]
            self.assertEqual([after.value(p, "process") for p in providers], [None, ":game", ":web"])
            self.assertEqual([after.value(p, "name") for p in providers], [patch_apk.PROVIDER, patch_apk.OTHER_PROVIDERS + "1", patch_apk.OTHER_PROVIDERS + "2"])
            self.assertEqual(len({after.value(p, "authorities") for p in providers}), 3)
            self.assertEqual(after.value(after.first("manifest"), "package"), "com.example.\u0644\u0639\u0628\u0629")
            activities = [after.value(p, "name") for p, path in after.elements() if path.endswith("/activity")]
            self.assertEqual(activities, ["A0", "A1", "A2", "A3", patch_apk.PICK_FILE])
            for position in providers:
                node = after.nodes[position]
                ids = [after.ids[node.u32(at + 4)] for at in after._attributes(node)]
                self.assertEqual(ids, sorted(ids), "Android searches attributes by id")

    def test_the_package_name_is_the_main_process(self):
        raw = manifest(True, ["", "com.example.\u0644\u0639\u0628\u0629", ":game"])
        self.assertEqual(patch_apk.game_processes(axml.Manifest(raw)), ["", ":game"])

    def test_no_more_processes_than_there_are_providers(self):
        source = (patch_apk.HERE / "java/robian/embed/Processes.java").read_text()
        most = patch_apk.MOST_PROCESSES
        self.assertEqual(source.count("extends BootstrapProvider"), most - 1)
        self.assertIn(f"class P{most - 1} ", source)
        patch_apk.patch_manifest(manifest(True, [f":p{i}" for i in range(most - 1)]))
        with self.assertRaisesRegex(patch_apk.PatchError, "processes"):
            patch_apk.patch_manifest(manifest(True, [f":p{i}" for i in range(most)]))

    def test_native_games_get_code(self):
        after = axml.Manifest(patch_apk.patch_manifest(manifest(True, [""], has_code=False))[0])
        self.assertEqual(after.value(after.first("manifest/application"), "hasCode"), axml.NONE)

    def test_long_strings(self):
        for utf8 in (True, False):
            text = axml.Manifest(manifest(utf8))
            for value in ("x" * 200, "\u0644" * 5000, "\U0001F600" * 3 if not utf8 else "y"):
                index = text.string(value)
                self.assertEqual(axml.Manifest(text.pack()).text(index), value)


class RefusalTest(unittest.TestCase):
    def test_games_it_cannot_patch(self):
        plain = axml.Manifest(manifest(True, [""]))
        patch_apk.inspect(["classes.dex", "lib/arm64-v8a/libgame.so"], plain)
        for copy in patch_apk.OTHER_COPIES:
            with self.assertRaisesRegex(patch_apk.PatchError, "already"):
                patch_apk.inspect([f"lib/arm64-v8a/{copy}"], plain)
        split = manifest(True, [""], extra=[("meta-data", {"name": "com.android.vending.splits.required", "value": True})])
        with self.assertRaisesRegex(patch_apk.PatchError, "split"):
            patch_apk.inspect([], axml.Manifest(split))

    def test_a_patched_game_gets_a_new_engine_when_asked(self):
        plain = axml.Manifest(manifest(True, [""]))
        patch_apk.inspect(["lib/arm64-v8a/librobian_embed.so"], plain, replace_engine=True)
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "patched.apk"
            raw = manifest(True, [""])
            engine = b"dex\n" + ("L" + patch_apk.PROVIDER.replace(".", "/") + ";").encode()
            with zipfile.ZipFile(path, "w") as apk:
                apk.writestr("AndroidManifest.xml", raw)
                apk.writestr("classes.dex", b"dex\ngame")
                apk.writestr("classes2.dex", engine)
                apk.writestr(patch_apk.BUILT, b"com.example.Parts\n0123456789abcdef\n")
                apk.writestr("lib/arm64-v8a/librobian_embed.so", b"old")
            base = patch_apk.read_part(path, path.name)
            self.assertEqual(patch_apk.earlier_engine(base), ("classes2.dex", "com.example.Parts"))
            patch_apk.engine_files(base, [], b"new dex", b"menu", patch_apk.earlier_engine(base))
            self.assertEqual(set(base.files), {"AndroidManifest.xml", "classes2.dex", patch_apk.MENU, patch_apk.BUILT})
            # What the first patch lacked, and no second engine.
            updated = base.files["AndroidManifest.xml"]
            paths = [p for _, p in axml.Manifest(updated).elements()]
            self.assertEqual([paths.count(p) for p in ("manifest/application/activity", "manifest/queries/package", "manifest/application/provider")], [2, 1, 0])
            self.assertIsNone(patch_apk.update_manifest(updated))
            self.assertIsNone(patch_apk.update_manifest(patch_apk.patch_manifest(raw)[0]), "the manifest stays")
            self.assertEqual(base.files["classes2.dex"], b"new dex")
            self.assertTrue(base.files[patch_apk.BUILT].startswith(b"com.example.Parts\n"))
            with zipfile.ZipFile(path, "a") as apk:
                apk.writestr("classes2.dex", b"dex\nother")
            with self.assertRaisesRegex(patch_apk.PatchError, "cannot be found"):
                patch_apk.earlier_engine(patch_apk.read_part(path, path.name))

    def test_abis_are_the_games_own(self):
        choose = patch_apk.choose_abis
        self.assertEqual(choose(["lib/armeabi-v7a/libgame.so"]), ["armeabi-v7a"])
        self.assertEqual(choose(["lib/armeabi-v7a/a.so", "lib/arm64-v8a/a.so", "lib/x86_64/a.so"]), ["arm64-v8a", "armeabi-v7a"])
        self.assertEqual(choose(["classes.dex"]), ["arm64-v8a"])
        with self.assertRaisesRegex(patch_apk.PatchError, "x86"):
            choose(["lib/x86/libgame.so"])


def part(split="", names=(), activities=()) -> patch_apk.Part:
    raw = manifest(True, activities, split=split)
    return patch_apk.Part(Path("x.apk"), ["AndroidManifest.xml", *names], raw, axml.Manifest(raw))


class SplitTest(unittest.TestCase):
    def test_the_library_goes_beside_the_games_own(self):
        base, arm64, arm, x86 = part(), part("config.arm64_v8a", ["lib/arm64-v8a/g.so"]), part("config.armeabi_v7a", ["lib/armeabi-v7a/g.so"]), \
            part("config.x86", ["lib/x86/g.so"])
        feature = part("maps.config.arm64_v8a", ["lib/arm64-v8a/m.so"])
        variant = part("config.arm64_v8a", ["lib/arm64-v8a/g.so"])
        places = patch_apk.library_places
        self.assertEqual(places(base, [feature, arm64, variant, arm, x86, part("config.en")]), {"arm64-v8a": [arm64, variant], "armeabi-v7a": [arm]})
        self.assertEqual(places(base, [part("config.en")]), {"arm64-v8a": [base]})
        self.assertEqual(places(base, [feature]), {"arm64-v8a": [feature]})
        own = part("", ["lib/arm64-v8a/g.so"])
        self.assertEqual(places(own, [feature]), {"arm64-v8a": [own]})
        with self.assertRaisesRegex(patch_apk.PatchError, "x86"):
            places(base, [x86])

    def test_bases_are_told_from_splits_by_their_manifest(self):
        base, split, whole = part(), part("config.en"), part()
        self.assertEqual(patch_apk.games({"splits/a.apk": split, "splits/b.apk": base, "standalones/c.apk": whole}), [(base, [split]), (whole, [])])
        with self.assertRaisesRegex(patch_apk.PatchError, "base"):
            patch_apk.games({"a.apk": split})
        with self.assertRaisesRegex(patch_apk.PatchError, "all parts"):
            patch_apk.inspect([], split.manifest)

    def test_required_splits_are_fine_when_they_are_there(self):
        needy = axml.Manifest(manifest(True, [""], extra=[("meta-data", {"name": "com.android.vending.splits.required", "value": True})]))
        patch_apk.inspect([], needy, has_splits=True)

    def test_processes_of_splits_count(self):
        base, feature = part(activities=["", ":a"]), part("maps", activities=["", ":a", ":map"])
        self.assertEqual(patch_apk.patch_manifest(base.raw, [feature.manifest])[1], ["", ":a", ":map"])

    def test_only_the_apks_of_an_archive_change(self):
        with tempfile.TemporaryDirectory() as folder:
            source, target = Path(folder) / "a.xapk", Path(folder) / "b.xapk"
            with zipfile.ZipFile(source, "w") as archive:
                archive.writestr("manifest.json", b"{}" * 90, zipfile.ZIP_DEFLATED)
                archive.writestr("Android/obb/", b"")
                archive.writestr("Android/obb/main.obb", bytes(range(256)) * 99)
                archive.writestr("../base.apk", b"old base")
                archive.writestr("config.en.APK", b"old split")
            names = bundle.apks(source)
            self.assertEqual(names, ["../base.apk", "config.en.APK"])
            (Path(folder) / "in").mkdir()
            paths = bundle.extract(source, names, Path(folder) / "in")
            self.assertEqual([path.read_bytes() for path in paths.values()], [b"old base", b"old split"])
            self.assertTrue(all(path.parent.name == "in" for path in paths.values()))
            paths["../base.apk"].write_bytes(b"the new base" * 9)
            bundle.replace(source, target, paths)
            with zipfile.ZipFile(source) as old, zipfile.ZipFile(target) as new:
                self.assertIsNone(new.testzip())
                self.assertEqual(new.namelist(), old.namelist())
                self.assertEqual(new.read("../base.apk"), b"the new base" * 9)
                for name in ("manifest.json", "Android/obb/main.obb", "config.en.APK"):
                    self.assertEqual(new.read(name), old.read(name))
                    self.assertEqual(new.getinfo(name).compress_type, old.getinfo(name).compress_type)
            with zipfile.ZipFile(source, "a") as archive:
                archive.writestr("AndroidManifest.xml", b"")
            self.assertEqual(bundle.apks(source), [], "an APK with APKs in its files is an APK")


class ZipTest(unittest.TestCase):
    def test_old_files_stay_where_they_are(self):
        with tempfile.TemporaryDirectory() as folder:
            source, target = Path(folder) / "a.apk", Path(folder) / "b.apk"
            with zipfile.ZipFile(source, "w") as apk:
                apk.comment = b"note"
                apk.writestr("AndroidManifest.xml", b"old" * 50, zipfile.ZIP_DEFLATED)
                apk.writestr("assets/\u0644.bin", bytes(range(256)) * 40)
                apk.writestr("META-INF/CERT.RSA", b"signature")
                apk.writestr("META-INF/services/x", b"kept")
            # A v2 signing block between the files and their directory.
            raw = source.read_bytes()
            end = raw.rindex(b"PK\x05\x06")
            directory = struct.unpack_from("<I", raw, end + 16)[0]
            block = b"\x11" * 100
            block = struct.pack("<Q", len(block) + 24) + block + struct.pack("<Q", len(block) + 24) + b"APK Sig Block 42"
            source.write_bytes(raw[:directory] + block + raw[directory:end + 16] + struct.pack("<I", directory + len(block)) + raw[end + 20:])

            files = {"AndroidManifest.xml": b"new", "classes2.dex": b"dex", "lib/arm64-v8a/libx.so": b"\x7fELF" * 9}
            apkzip.add_files(source, target, files)
            with zipfile.ZipFile(source) as old, zipfile.ZipFile(target) as new:
                self.assertIsNone(new.testzip())
                self.assertEqual(sorted(new.namelist()), sorted({*old.namelist(), *files} - {"META-INF/CERT.RSA"}))
                self.assertEqual(new.getinfo("assets/\u0644.bin").header_offset, old.getinfo("assets/\u0644.bin").header_offset)
                self.assertEqual(new.comment, b"note")
                written = target.read_bytes()
                for name, alignment in (("AndroidManifest.xml", 4), ("classes2.dex", 4), ("lib/arm64-v8a/libx.so", 16384)):
                    at = new.getinfo(name).header_offset
                    start = at + 30 + sum(struct.unpack_from("<HH", written, at + 26))
                    self.assertEqual(start % alignment, 0)
                    self.assertTrue(written[start:].startswith(files[name]))
            self.assertNotIn(b"APK Sig Block 42", written)


class MenuTest(unittest.TestCase):
    def test_only_what_the_menu_needs_is_packed(self):
        with tempfile.TemporaryDirectory() as folder:
            app = Path(folder) / "app.apk"
            files = {"AndroidManifest.xml": b"m", "resources.arsc": b"r" * 9, "classes.dex": b"x", "classes2.dex": b"dex" + menu.ENTRY.encode(),
                     "res/a.xml": b"a", "assets/config.json": b"{}", "assets/junit.jar": b"j", "lib/arm64-v8a/libblackbox.so": b"b",
                     "lib/arm64-v8a/libandroidx.graphics.path.so": b"\x7fELF", "META-INF/CERT.RSA": b"c", "META-INF/services/x": b"s"}
            with zipfile.ZipFile(app, "w", zipfile.ZIP_DEFLATED) as apk:
                for name, data in files.items():
                    apk.writestr(name, data)
            packed = menu.pack(app)
            self.assertEqual(packed, menu.pack(app))
            raw = gzip.decompress(packed)
            with zipfile.ZipFile(io.BytesIO(raw)) as inner:
                self.assertIsNone(inner.testzip())
                self.assertEqual(set(files) - set(inner.namelist()), {"assets/junit.jar", "lib/arm64-v8a/libblackbox.so", "META-INF/CERT.RSA"})
                for entry in inner.infolist():
                    self.assertEqual(entry.compress_type, zipfile.ZIP_STORED)
                    start = entry.header_offset + 30 + sum(struct.unpack_from("<HH", raw, entry.header_offset + 26))
                    self.assertEqual(start % (16384 if entry.filename.endswith(".so") else 4), 0)

    def test_an_app_without_the_menu_is_refused(self):
        with tempfile.TemporaryDirectory() as folder:
            app = Path(folder) / "app.apk"
            with zipfile.ZipFile(app, "w") as apk:
                apk.writestr("classes.dex", b"x")
                apk.writestr("resources.arsc", b"r")
            with self.assertRaisesRegex(menu.MenuError, "no in-game menu"):
                menu.pack(app)

    def test_a_build_older_than_its_sources_is_not_used(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            source, apk = root / "app/src/main/A.kt", root / "app/build/outputs/apk/debug/app-debug.apk"
            for path in (source, apk, root / "app/build.gradle.kts"):
                path.parent.mkdir(parents=True, exist_ok=True)
                path.touch()
                os.utime(path, (1000, 1000))
            os.utime(apk, (2000, 2000))
            self.assertEqual(menu.newest_app(root), apk)
            os.utime(source, (3000, 3000))
            self.assertIsNone(menu.newest_app(root))

    def test_the_menu_has_a_process_of_its_own(self):
        for utf8 in (True, False):
            raw = manifest(utf8, ["", ":game"])
            after = axml.Manifest(patch_apk.patch_manifest(raw)[0])
            service = after.first("manifest/application/service")
            self.assertEqual((after.value(service, "name"), after.value(service, "process")), (patch_apk.MENU_SERVICE, patch_apk.MENU_PROCESS))
            self.assertEqual(after.value(after.first("manifest/uses-permission"), "name"), patch_apk.OVERLAY)
            picker = [p for p, path in after.elements() if path == "manifest/application/activity"][-1]
            self.assertEqual((after.value(picker, "name"), after.value(picker, "process")), (patch_apk.PICK_FILE, patch_apk.MENU_PROCESS))
            self.assertEqual(after.attribute(picker, "theme")[1:], (axml.REFERENCE, 0x01030010))
            ids = [after.ids[after.nodes[picker].u32(at + 4)] for at in after._attributes(after.nodes[picker])]
            self.assertEqual(ids, sorted(ids), "Android searches attributes by id")
            self.assertNotIn(patch_apk.MENU_PROCESS, patch_apk.patch_manifest(raw)[1], "no engine there")
            self.assertEqual(after.value(after.first("manifest/application"), "appComponentFactory"), patch_apk.FACTORY)
            package = after.first("manifest/queries/package")
            self.assertEqual(after.value(package, "name"), patch_apk.APP)
            again = axml.Manifest(patch_apk.patch_manifest(after.pack())[0])
            self.assertEqual([path for _, path in again.elements()].count("manifest/uses-permission"), 1)
            self.assertEqual([path for _, path in again.elements()].count("manifest/queries/package"), 1)

    def test_the_games_own_factory_is_kept(self):
        for name, full in (("", ""), ("androidx.core.app.CoreComponentFactory", "androidx.core.app.CoreComponentFactory"),
                           (".Parts", "com.example.\u0644\u0639\u0628\u0629.Parts"), ("Parts", "com.example.\u0644\u0639\u0628\u0629.Parts")):
            game = axml.Manifest(manifest(True, [""], has_code=False))
            if name:
                game.set_text(game.first("manifest/application"), "appComponentFactory", name)
            self.assertEqual(patch_apk.own_factory(game), full)
            after = axml.Manifest(patch_apk.patch_manifest(game.pack())[0])
            application = after.nodes[after.first("manifest/application")]
            ids = [after.ids[application.u32(at + 4)] for at in after._attributes(application)]
            self.assertEqual(ids, sorted(set(ids)), "each once, and Android searches them by id")
            self.assertEqual(patch_apk.own_factory(after), patch_apk.FACTORY)


class Failure(unittest.TestCase):
    def test_errors_come_before_later_warnings(self):
        printed = "a.cc:1:2: fatal error: 'x.h' file not found\n#include <x.h>\n^\n" + "b.cc:3: warning: old\n" * 1000
        self.assertEqual(patch_apk.failure(printed), "a.cc:1:2: fatal error: 'x.h' file not found\n#include <x.h>\n^")

    def test_without_errors_the_end_is_kept(self):
        self.assertEqual(patch_apk.failure("x" * 5000 + "end"), "x" * 3997 + "end")


if __name__ == "__main__":
    unittest.main()
