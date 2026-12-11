# Varelo Remote (RustDesk fork) – notes for Claude

Branch `varelo` is Varelo's remote-help build; upstream is https://github.com/rustdesk/rustdesk
(remote `upstream`). AGENTS.md is upstream's guide for RustDesk itself.

- Build: `./varelo-build.sh` (local only; skips Rust when unchanged).
- Before upload: Play Protect pre-scan of that exact APK on the Varelo_Test emulator
  (install through Files, "Scan app", wait for "looks safe").
- Upload: `./varelo-upload.sh` (the user runs it; needs their ssh session). It uploads the APK
  matching `.varelo-build/out/rustdesk-varelo.sha256`, never one picked by name.
- Upstream merge: `git merge <tag>`; fetch `libs/hbb_common` to the tag's submodule commit;
  conflicts so far were Varelo's JNI functions next to upstream's (keep both).
- Never print the signing password (~/.rustdesk-varelo-signing).
