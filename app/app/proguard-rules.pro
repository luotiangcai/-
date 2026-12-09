# ProGuard / R8 rules for omi-lite.
# The debug and release builds currently run with minification disabled, so these
# rules are documentation only. They are ready for when `isMinifyEnabled = true`.

# Keep OkHttp / Okio internals that are accessed through reflection.
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**

# The app talks to its backend with plain JSON (org.json), no model classes need keeping.
