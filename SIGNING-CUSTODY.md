# Velo signing and recovery

Published Velo 2.3.1 uses Windows' original Android debug keystore. The
certificate SHA-256 (public fingerprint) is:

```
83:DF:46:47:FB:3A:46:53:AB:B4:DC:B1:4A:3B:B0:3B:93:C1:CD:74:AB:ED:A7:F6:D9:6C:99:EF:92:3F:44:9E
```

Before publishing the next update, archive a copy of the exact signing keystore
in **encrypted off-device storage you control**. Verify you can open
that archive and that the restored key has the same certificate fingerprint.
Keep credentials private, separate from the archive. Do not upload the key to
GitHub, attach it in chat, or rely on Android Studio regenerating it.
On Windows the default location is `%USERPROFILE%\.android\debug.keystore`
unless the build uses another Android user home or signing configuration.

After signing, run `apksigner verify --verbose --print-certs <apk>` and compare
the signer fingerprint before testing or publishing. Use package
`com.vlcxplayer.app` and a higher version code. Install as an update without
uninstalling or clearing storage. Before updating from a build with Vault, export any files you want to keep and verify the copies. A signing-key backup is not a media backup.
