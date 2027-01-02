# Virtual environment

## Compatibility fixes
- **JNI hooks**: ART's layout is checked before hooking. If the check fails, JNI hooks are turned off instead of guessed.
- **Files**: fixed path replacement, argument types and `O_TMPFILE` in the native file hooks.
- **The app's own folder**: `/data/data/<package>` written in an app reaches its virtual folder from `java.nio` and C++ too, and not only from `java.io.File`. Not covered: programs the app starts, `dlopen`, and direct system calls.
- **Jobs and providers**: job IDs are found by signature, and providers are not added twice.

## Crashes
- **The original error is kept**: nothing claims to recover from a crash or changes its stack trace.
- **Who crashed**: each process is recorded, so another service's crash is not shown as the game's.
- **Session files**: Java errors, native load failures and Android's tombstone are saved per process. No root needed.
- **Long reports**: shown in small pieces, so a large log does not freeze the app.

## Tried and failed
Do not repeat these.

- **Handlers that claim to recover from crashes**: they swallowed the error and hid what really happened.
- **A whole log in one text view**: a 2 MB report froze the app.
- **Another UID from `Binder.getCallingUid`**: Android compares it with the process's real one in every content provider, so a guest was refused its own provider's files. Since Android 12 that method may not call Java either.
- **Another UID from `Os.getuid` or `Process.myUid`**: apps compare it with `Binder.getCallingUid`, which stays the real one. Firebase Messaging crashed the app on each message, and Android refused permissions the app has.
- **Hook memory placed with `MAP_FIXED`**: it could replace the game's own executable code and crash it. Dobby now only takes a free address.
- **A hook on `faccessat`**: on 32-bit ARM its first instructions are a branch that Dobby moves wrongly, and the call crashed.

## Testing
The native file hooks run without a phone: `blackbox/Bcore/src/test/cpp/native_paths/run.sh` (NDK and QEMU).

Build the app, start a game and watch:

```bash
adb logcat -s GuestCrash GuestCrashEvidence AndroidRuntime CrashMonitor
```

## Limits
- The saved files are clues, not proof of the cause.
- Native tombstones are saved but not decoded.
- These fixes are not confirmed to make any particular game work.
