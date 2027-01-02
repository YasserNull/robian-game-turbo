# Change Log

## 1.2.0

- Virtual environment: apps that choose which saved logins to offer, such as Instagram, no longer crash on their login screen.
- Virtual environment: fixed three faults that kept Google's sign-in screen from opening when you press Sign in in the Play Store. Installing another app no longer drops Google from the account types, Play services no longer refuses the request, and its question about app restrictions no longer fails.
- Virtual environment: an app that sends a broadcast while another process it is meant for is still starting, such as the Play Store when it opens, no longer crashes.
- Virtual environment: apps can now see which account types can be added before any account exists.
- Virtual environment: an install that fails now says so and gives the reason, instead of passing for a success.
- Virtual environment: removing or reinstalling an app no longer leaves its old screens, services and account type behind, and all its content providers work after a reinstall.
- Virtual environment: on Android 16 QPR1 and later, a service an app binds to is now handed to the app. It was lost on the way, so the app waited for ever, as when Google's sign-in screen never opened.
- Virtual environment: Google's sign-in screen no longer crashes as it opens.
- Virtual environment: Google's sign-in screen no longer closes itself a moment after it appears.
- Virtual environment: apps that read the SIM card's serial number, such as Google Play services, no longer crash.
- Virtual environment: an app that starts a service is now told its name. It was told there was no such service.
- Virtual environment: Google Play services no longer crashes while it registers the virtual device.
- Virtual environment: an app that asks about users and is refused by Android now gets an empty answer instead of crashing.
- Virtual environment: games that ask to be told of screenshots or screen recordings, such as Roblox, no longer crash.
- Virtual environment: games that download extra files with Android's download manager can now do so, and are told when a download ends.
- Virtual environment: games that ask Android for their game mode no longer crash on Android 12 and later.
- Virtual environment: notifications and widgets of an app that open different screens no longer all open the same one.
- Virtual environment: a pending intent that an app sends itself is now sent, and the app is told when it is done. It was dropped without a word.
- Virtual environment: apps can open, save and share files through their own or another app's file provider. The file mode was lost on the way.
- Virtual environment: apps that note the use of a permission no longer crash on Android 12 and later.
- Virtual environment: when Android refuses a request, the app now gets the refusal it can handle. It crashed on an answer of the wrong type, and a request that failed was made twice.
- Virtual environment: apps are now told when there is no network, and no longer try to connect through one that does not exist.
- Virtual environment: an app that opens a link or screen no app on the phone can open now gets Android's own error, which it can handle, instead of crashing.
- Virtual environment: Java's file functions follow the app's own folder again, so a file's canonical path is the same wherever an app asks for it. The hooks for them were never put in place.
- Virtual environment: apps made for Android 13 or older that load code from a file no longer fail on Android 14 and later.
- Virtual environment: a service runs once whatever it is asked to do, stops only when its last task is done, and ends when nothing uses it. Each kind of request used to start another copy of it, which left Google's sign-in screen waiting for ever.
- Virtual environment: apps that ask about the phone's SIM cards, such as Google Play services while it registers the device, no longer crash when Android does not tell them.
- Virtual environment: Google's servers now accept the virtual device, so signing in no longer fails with a network error. They were sent a made-up IMEI that no phone can have, and refused to register the device.
- Virtual environment: apps can use content providers that run in another process again on Android 12 and later. Android refused the request and the app was handed an empty answer, which also kept Google Play services from storing the device's number.
- Virtual environment: Google Play services inside the virtual environment keeps its settings and the device's number in its own storage. It was sent to the phone's Play services, which refused it.
- Virtual environment: apps are told when data they watch changes, in their own content providers and in the phone's, such as the volume and settings. These notices never arrived: Google sign-in waited for one to learn that the device was registered, and then reported a network error.
- Virtual environment: messages between the parts of a game arrive once, and also when the part they are for does not run: it is started for them. They came twice or more when several filters matched, never reached a part that was closed, and lost their first result.
- Virtual environment: what a game asks Android to do later, such as the buttons of its notifications and its messages to itself, reaches the game, and starts it when it does not run. Google sign-in and other services see the game as the one that asked, not Robian Game Turbo.
- Virtual environment: alarms work, so a game can notify you later, for example when your energy is full, even when it is closed. They were thrown away.
- Virtual environment: games and apps can keep the phone awake while they work, such as during a download with the screen off. Their requests were ignored.
- Virtual environment: a content provider of one game or app sees which other one asks it, and no longer Robian Game Turbo, so providers that answer only certain apps work.
- Virtual environment: games no longer freeze for good, and a game that closed opens again: once Google Play services had restarted itself, every game and app waited for the virtual environment, which waited for them.
- Virtual environment: Google Play services no longer crash on Android 13 and newer soon after a game starts, so games keep their connection to them.
- Virtual environment: Google Play services no longer crash on phones with ultra-wideband (UWB) hardware.
- Virtual environment: without a Google account, games can now reach the advertising ID, message tokens and Play Games of Google Play services; purchases and license checks still need an account.
- Virtual environment: purchase, account and Play Games sign-in screens that a game opens through Google Play now give the game their answer, instead of counting as cancelled at once.
- Virtual environment: apps that receive a Firebase message no longer crash with "Binding only allowed within app", and an app is no longer refused a permission it has, such as internet access, when it asks by its own user number.
- Virtual environment: the Play Store and Google's other apps now see the Google account you signed in to, also after the virtual environment restarts. The Play Store asked to sign in again, and then said the account was already there.
- Virtual environment: apps that ask for all accounts at once now get them. They were told there are none.
- Virtual environment: apps now find the screens and services of the other apps in the virtual environment. Links to the Play Store found no app, and the Play Store could not read its own saved settings.
- Virtual environment: the Play Store can answer a game that checks its license. It refused every game, which then asked to install or update Google Play.
- Virtual environment: the Play Store no longer closes when you open one of its pages. Android refused its question about work profiles.
- Corrected the name of the NFC transaction permission.

## 1.1.0

- The root module can now be installed from KernelSU. KernelSU has no Zygisk of its own, so it needs a Zygisk module such as Zygisk Next.
- The module's install messages no longer name Magisk only.
