# tv-cleanup

Stuff for debloating and customizing two Android TVs over adb.

- **My TV** (TCL, Android TV 12): debloat lists, `restore.sh`, and `quickpanel/`, a small quick settings app. How I did it is in `PLAYBOOK.md`.
- **Parents' TV** (Sony Bravia, Android TV 10): everything in `main_hub/`.
  - `main_hub/hjem/` is Hjem, a custom home screen with a screensaver, quick settings and volume fixes for their Bluesound POWERNODE.
  - Notes are in `main_hub/NOTES.md`, and `main_hub/restore.sh` undoes my changes.

## Building the apps

Needs the Android SDK (build-tools 34, platform 34).

```
cd main_hub/hjem
./build.sh            # build
./build.sh install    # build + install on the TV over adb
```

Default TV is `192.168.50.82:5555`, change with `TV=ip:port ./build.sh install`. `quickpanel/` works the same way.

The `.keystore` files are not in git (backed up in `~/keystore-backup`). Updates have to be signed with the same key, so don't lose them.
