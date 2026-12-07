# XLauncher

iOS-style launcher for Android tablets (built for the Redmi Pad 2 4G).

## Build
1. Open this folder in Android Studio (Koala or newer). Let Gradle sync.
2. Build > Build APK(s), or press Run with the tablet connected over USB debugging.
3. On the tablet: press Home, pick XLauncher, choose "Always".

## Motion
- Spring press: icons shrink and bounce back when touched.
- Open/close zoom: the tapped icon expands to fill the screen, then the app launches; returning home shrinks it back into the icon.
- Parallax pages: neighbouring pages scale and fade as you swipe.
- Long-press any icon: wiggle mode; tap an icon to uninstall it, tap Done (or Back/Home) to exit.
- Translucent dock with your default Phone, Messages, Browser and Camera apps.

minSdk 30, targetSdk 34. Edit the constants in MainActivity.kt (cell size 130dp, spring settings, animation durations) to taste.
