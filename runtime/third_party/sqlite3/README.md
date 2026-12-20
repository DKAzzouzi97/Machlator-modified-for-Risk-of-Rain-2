# SQLite 3.50.4 (amalgamation)

`sqlite3.c` and `sqlite3.h` are SQLite's amalgamation, version 3.50.4, unchanged. SQLite is in the public domain
(https://sqlite.org/copyright.html). Taken from the `deps/sqlite3` folder of the npm package better-sqlite3 12.4.1, with
that package's one patch (`deps/patches/1208.patch`, two constants of the date functions written as products) reversed.

Built into its own library, `libmlr_sqlite3.so` (target `mlr_sqlite3` in `android-app/CMakeLists.txt`, `build_sqlite`
in `tools/build_apk.py`), with the options of `mlr_sqlite_config.h`. The runtime opens it at start and registers its
functions as macOS's `/usr/lib/libsqlite3.dylib` (`runtime/darwin/darwin_crt.cpp`, list in
`runtime/darwin/sqlite_exports.inc`): Android has no SQLite library an app may load.
