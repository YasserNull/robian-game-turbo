



#include "IO.h"
#include <cstdint>
#include "Log.h"
#include "Utils/SandboxPaths.h"

jmethodID getAbsolutePathMethodId;

list<IO::RelocateInfo> relocate_rule;

char *replace(const char *str, const char *src, const char *dst) {
    if (!str || !src || !dst || !*src) return nullptr;
    size_t srcLen = strlen(src), dstLen = strlen(dst), size = strlen(str);
    for (const char *pos = str; (pos = strstr(pos, src)); pos += srcLen) {
        if (dstLen > srcLen && size > SIZE_MAX - (dstLen - srcLen) - 1) return nullptr;
        size = size - srcLen + dstLen;
    }
    if (size == SIZE_MAX) return nullptr;
    char *result = static_cast<char *>(malloc(size + 1));
    if (!result) return nullptr;
    char *write = result;
    const char *left = str;
    const char *right;
    while ((right = strstr(left, src))) {
        size_t prefix = right - left;
        memcpy(write, left, prefix);
        write += prefix;
        memcpy(write, dst, dstLen);
        write += dstLen;
        left = right + srcLen;
    }
    memcpy(write, left, strlen(left) + 1);
    return result;
}

const char *IO::redirectPath(const char *__path) {
    if (!__path) return nullptr;
    
    if (strstr(__path, "resource-cache")) {
        ALOGD("Blocking resource-cache path: %s", __path);
        return "/dev/null";
    }
    
    
    if (strstr(__path, "@idmap")) {
        ALOGD("Blocking idmap path: %s", __path);
        return "/dev/null";
    }
    
    
    if (strstr(__path, "systemui") && (strstr(__path, ".frro") || strstr(__path, "-accent-") || strstr(__path, "-dynamic-") || strstr(__path, "-neutral-"))) {
        ALOGD("Blocking systemui problematic path: %s", __path);
        return "/dev/null";
    }
    
    
    if (strstr(__path, "data@resource-cache@")) {
        ALOGD("Blocking data@resource-cache@ pattern: %s", __path);
        return "/dev/null";
    }
    
    
    if (strstr(__path, ".frro")) {
        ALOGD("Blocking .frro file: %s", __path);
        return "/dev/null";
    }
    
    
    if (strstr(__path, "systemui")) {
        ALOGD("Blocking systemui path: %s", __path);
        return "/dev/null";
    }

    list<IO::RelocateInfo>::iterator iterator;
    for (iterator = relocate_rule.begin(); iterator != relocate_rule.end(); ++iterator) {
        IO::RelocateInfo info = *iterator;
        if (strstr(__path, info.targetPath) && !strstr(__path, "/blackbox/")) {
            char *ret = replace(__path, info.targetPath, info.relocatePath);
            
            return ret ? ret : __path;
        }
    }
    return __path;
}

jstring IO::redirectPath(JNIEnv *env, jstring path) {




    return BoxCore::redirectPathString(env, path);
}

jobject IO::redirectPath(JNIEnv *env, jobject path) {






    return BoxCore::redirectPathFile(env, path);
}

void IO::addRule(const char *targetPath, const char *relocatePath) {
    IO::RelocateInfo info{};
    info.targetPath = targetPath;
    info.relocatePath = relocatePath;
    relocate_rule.push_back(info);
    if (strcmp(targetPath, "/sandbox") == 0) {
        installSandboxPaths(relocatePath);
    } else if (strncmp(targetPath, "/data/data/", 11) == 0 || strncmp(targetPath, "/data/user/", 11) == 0 ||
               strstr(targetPath, "/Android/data/") != nullptr ||
               strstr(targetPath, "/Android/obb/") != nullptr) {
        // java.nio and C++ code reach the app's own folder by a path written in them, past the
        // Java hooks, which see only java.io.File and android.system.Os.
        installNativePathRedirect(targetPath, relocatePath);
    }
}

void IO::init(JNIEnv *env) {
    jclass tmpFile = env->FindClass("java/io/File");
    getAbsolutePathMethodId = env->GetMethodID(tmpFile, "getAbsolutePath", "()Ljava/lang/String;");
}
