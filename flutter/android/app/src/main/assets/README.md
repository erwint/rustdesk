# adi-registration.properties

Google's Android developer verification proves that `com.ryowave.varelo.remote` belongs to
our developer account with an APK that is signed with our key and carries a token from Play
Console in `assets/adi-registration.properties`.

The token is kept out of git (it ties the app to the developer account). On a fresh
checkout, put it here from the password store, as a file with the token as its only line:

    flutter/android/app/src/main/assets/adi-registration.properties

It is only needed when Play Console asks for proof of ownership again (e.g. for an
additional key under "Android developer verification" → Package names). Builds work
without it.
