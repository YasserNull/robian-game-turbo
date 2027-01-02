#include <sys/types.h>
#include "zygisk.hpp"
#include "hooks.h"
#include "cpu_file.h"
#include "engine/device/device.h"
#include "engine/device/overrides.h"
#include "engine/session_log.h"
#include "settings.h"
#include "profile_config.h"
#include "engine_host.h"
#include "screen/screen.h"
#include <cstdlib>
#include <string>
#include <unistd.h>
#include "log.h"

// Zygisk host for the shared graphics engine. The engine installs its own
// EGL/Vulkan hooks; this class only reads the profile and starts it, next to the
// module's host services (system properties, cpuinfo, Java display hooks).
class GameModule : public zygisk::ModuleBase {
public:
    void onLoad(zygisk::Api* api, JNIEnv* env) override {
        api_ = api;
        env_ = env;
    }
    void preAppSpecialize(zygisk::AppSpecializeArgs* args) override {
        auto read = [&](jstring value) {
            std::string result;
            if (!value) return result;
            const char* text = env_->GetStringUTFChars(value, nullptr);
            if (text) {
                result = text;
                env_->ReleaseStringUTFChars(value, text);
            }
            return result;
        };
        std::string package = read(args->app_data_dir);
        while (!package.empty() && package.back() == '/') package.pop_back();
        dataDir_ = package;
        if (!package.empty()) package = package.substr(package.find_last_of('/') + 1);
        if (!game_module::validPackage(package)) {
            package = read(args->nice_name);
            package = package.substr(0, package.find(':'));
        }
        target_ = game_module::loadSettings(api_, package.c_str(), uint32_t(args->uid));
        if (target_) MODULE_INFO("[Zygisk] preAppSpecialize target=%s", game_module::packageName());
        // Tells the app that the module runs: that it is installed does not say so, as Zygisk can be off.
        // The app reads it in RootModule. Only its main process: games of the virtual environment run in the others.
        if (game_module::companionAnswered() && read(args->nice_name) == game_module::appPackage)
            setenv("ROBIAN_MODULE_RUNS", "1", 1);
        if (!target_) api_->setOption(zygisk::DLCLOSE_MODULE_LIBRARY);
    }
    void postAppSpecialize(const zygisk::AppSpecializeArgs*) override {
        if (!target_) return;
        MODULE_INFO("[Zygisk] postAppSpecialize target=%s", game_module::packageName());
        // The parts the game menu turns off or on, as in a patched game: a file of
        // each name in the game's files/robian, read as the game starts.
        const std::string folder = dataDir_ + "/files/robian/";
        auto set = [&folder](const char* name) { return access((folder + name).c_str(), F_OK) == 0; };
        game_module::initializeDobby();
        if (!dataDir_.empty() && set("on_game_log")) robian::engine::startSessionLog(folder + "logs");
        if (!dataDir_.empty() && set("off_engine")) {
            MODULE_WARN("[Zygisk] the engine is off in the game menu");
            return;
        }
        robian::device::hookProperties();
        game_module::cpu::registerHooks();
        robian::device::serveMemory();
        game_module::installHooks();
        // android.os.Build was filled in zygote, before the property hooks.
        (void)robian::device::applyBuildFields(env_);
        (void)game_module::screen::installJavaHooks(env_, dataDir_, !set("off_touches"));
        game_module::host::startEngine(dataDir_);
    }
    void preServerSpecialize(zygisk::ServerSpecializeArgs*) override {
        api_->setOption(zygisk::DLCLOSE_MODULE_LIBRARY);
    }

private:
    zygisk::Api* api_ = nullptr;
    JNIEnv* env_ = nullptr;
    bool target_ = false;
    std::string dataDir_;
};
REGISTER_ZYGISK_MODULE(GameModule)
REGISTER_ZYGISK_COMPANION(game_module::settingsCompanion)
