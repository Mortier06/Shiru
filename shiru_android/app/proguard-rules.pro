# OkHttp, Coil, kotlinx.serialization and the AndroidX libraries ship their own rules.

# jsoup can use re2j for regular expressions when it's present; it isn't here
-dontwarn com.google.re2j.**
