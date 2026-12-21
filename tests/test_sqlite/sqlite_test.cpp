// SQLite as a macOS game gets it: darwin_register_sqlite (darwin_crt.cpp) looks every function of sqlite_exports.inc up
// by name, as the runtime does with dlsym on libmlr_sqlite3.so, and registers it under its Darwin name. The test then
// uses a database only through what was registered, the calls SQLitePCL makes (Magic The Gathering Arena): version,
// open_v2, prepare_v2, bind, step, column_*, finalize, close.
#include <cstdio>
#include <cstring>
#include <map>
#include <string>

#include "third_party/sqlite3/sqlite3.h"

namespace machlator::darwin {
std::string remap_darwin_path(const char* path) { return std::string("/") + "remapped:" + path; }  // marks the call
}

extern "C" const char* const darwin_sqlite_functions[];
extern "C" int darwin_register_sqlite(void* lib, void* (*sym)(void*, const char*), void (*add)(void*, const char*, void*),
                                      void* ctx);

namespace {
std::map<std::string, void*> g_lib;      // what dlsym on the library would answer
std::map<std::string, void*> g_darwin;   // what the runtime registered (Darwin names)
std::string g_last_open;                 // the file name sqlite3_open_v2 got
int g_failed = 0;
void check(bool ok, const char* what) {
    if (!ok) ++g_failed;
    std::printf("%s %s\n", ok ? "ok  " : "FAIL", what);
}
template <typename F>
F fn(const char* darwin_name) {
    auto it = g_darwin.find(darwin_name);
    return it == g_darwin.end() ? nullptr : reinterpret_cast<F>(it->second);
}
int recording_open_v2(const char* name, sqlite3** db, int flags, const char* vfs) {
    g_last_open = name;
    // The test's real file: the marker the stub remap put in front of the path is taken off again.
    const char* real = std::strncmp(name, "/remapped:", 10) == 0 ? name + 10 : name;
    return sqlite3_open_v2(real, db, flags, vfs);
}
}  // namespace

int main(int argc, char** argv) {
#define MLR_SQLITE_FN(n) g_lib[#n] = reinterpret_cast<void*>(&n);
#include "darwin/sqlite_exports.inc"
#undef MLR_SQLITE_FN
    g_lib["sqlite3_open_v2"] = reinterpret_cast<void*>(&recording_open_v2);
    const int found = darwin_register_sqlite(
        nullptr, +[](void*, const char* n) -> void* { auto it = g_lib.find(n); return it == g_lib.end() ? nullptr : it->second; },
        +[](void*, const char* n, void* f) { g_darwin[n] = f; }, nullptr);
    char line[160];
    std::snprintf(line, sizeof line, "every listed function registered (%d of %zu)", found, g_lib.size());
    check(found == static_cast<int>(g_lib.size()) && g_darwin.size() == g_lib.size(), line);
    check(g_darwin.count("_sqlite3_prepare_v2") && g_darwin.count("_sqlite3_column_text") && g_darwin.count("_sqlite3_step"),
          "Darwin names have the leading underscore");
    check(!g_darwin.count("_sqlite3_config") && !g_darwin.count("_sqlite3_mprintf"), "variadic functions left out");
    check(g_darwin["_sqlite3_open_v2"] != g_lib["sqlite3_open_v2"], "sqlite3_open_v2 goes through the path wrapper");

    auto version = fn<int (*)()>("_sqlite3_libversion_number");
    check(version && version() == SQLITE_VERSION_NUMBER, "sqlite3_libversion_number (SQLitePCL's first call)");

    const std::string path = std::string(argc > 1 ? argv[1] : "/tmp") + "/sqlite_test.db";
    std::remove(path.c_str());
    sqlite3* db = nullptr;
    auto open_v2 = fn<int (*)(const char*, sqlite3**, int, const char*)>("_sqlite3_open_v2");
    check(open_v2 && open_v2(path.c_str(), &db, SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE, nullptr) == SQLITE_OK && db,
          "open_v2 creates the database file");
    check(g_last_open == "/remapped:" + path, "the absolute file name went through remap_darwin_path");
    auto exec = fn<int (*)(sqlite3*, const char*, int (*)(void*, int, char**, char**), void*, char**)>("_sqlite3_exec");
    check(exec(db, "CREATE TABLE loc(key TEXT PRIMARY KEY, text TEXT, n INTEGER, f REAL)", nullptr, nullptr, nullptr) == SQLITE_OK,
          "exec CREATE TABLE");
    auto prepare = fn<int (*)(sqlite3*, const char*, int, sqlite3_stmt**, const char**)>("_sqlite3_prepare_v2");
    auto bind_text = fn<int (*)(sqlite3_stmt*, int, const char*, int, void (*)(void*))>("_sqlite3_bind_text");
    auto bind_int64 = fn<int (*)(sqlite3_stmt*, int, sqlite3_int64)>("_sqlite3_bind_int64");
    auto bind_double = fn<int (*)(sqlite3_stmt*, int, double)>("_sqlite3_bind_double");
    auto step = fn<int (*)(sqlite3_stmt*)>("_sqlite3_step");
    auto finalize = fn<int (*)(sqlite3_stmt*)>("_sqlite3_finalize");
    sqlite3_stmt* st = nullptr;
    check(prepare(db, "INSERT INTO loc VALUES(?1, ?2, ?3, ?4)", -1, &st, nullptr) == SQLITE_OK, "prepare_v2 INSERT");
    bind_text(st, 1, "MainNav/Play", -1, SQLITE_TRANSIENT);
    bind_text(st, 2, "Jouer \xc3\xa0 Ar\xc3\xa8ne", -1, SQLITE_TRANSIENT);  // UTF-8
    bind_int64(st, 3, 6279135188200LL);
    bind_double(st, 4, 2.5);
    check(step(st) == SQLITE_DONE, "step INSERT");
    finalize(st);
    check(prepare(db, "SELECT text, n, f FROM loc WHERE key = ?1", -1, &st, nullptr) == SQLITE_OK, "prepare_v2 SELECT");
    bind_text(st, 1, "MainNav/Play", -1, SQLITE_STATIC);
    check(step(st) == SQLITE_ROW, "step SELECT gives a row");
    auto col_text = fn<const unsigned char* (*)(sqlite3_stmt*, int)>("_sqlite3_column_text");
    auto col_int64 = fn<sqlite3_int64 (*)(sqlite3_stmt*, int)>("_sqlite3_column_int64");
    auto col_double = fn<double (*)(sqlite3_stmt*, int)>("_sqlite3_column_double");
    check(std::strcmp(reinterpret_cast<const char*>(col_text(st, 0)), "Jouer \xc3\xa0 Ar\xc3\xa8ne") == 0, "column_text (UTF-8)");
    check(col_int64(st, 1) == 6279135188200LL, "column_int64");
    check(col_double(st, 2) == 2.5, "column_double");
    auto col_table = fn<const char* (*)(sqlite3_stmt*, int)>("_sqlite3_column_table_name");
    check(col_table && std::strcmp(col_table(st, 0), "loc") == 0, "column_table_name (column metadata built in)");
    finalize(st);
    auto close = fn<int (*)(sqlite3*)>("_sqlite3_close_v2");
    check(close && close(db) == SQLITE_OK, "close_v2");
    std::remove(path.c_str());
    std::printf("%s\n", g_failed ? "FAILED" : "all passed");
    return g_failed ? 1 : 0;
}
