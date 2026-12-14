// SPDX-License-Identifier: LGPL-2.1-or-later
#include "runtime.h"
#include "runtime_clock.h"
#include "sandbox.h"
#include <lua.hpp>

#include <algorithm>
#include <chrono>
#include <cstdlib>
#include <fstream>
#include <map>
#include <optional>
#include <set>
#include <utility>

namespace androidlua {
namespace {
namespace fs = std::filesystem;
using internal::CpuTime;
using internal::threadCpuTime;
using namespace std::chrono_literals;
constexpr size_t MaxResults = 64;
constexpr size_t MemoryLimit = 2 * 1024 * 1024;
constexpr size_t MaxPlugins = 32;
constexpr std::string_view Builtins[] = {"pinyin.date", "pinyin.time", "pinyin.symbol", "pinyin.timestamp"};

struct Shortcut {
    std::string code;
    std::string_view trigger;
    std::string formats;
    std::string order;
    bool prefix = false;
};

struct DateTimeConfig {
    Shortcut date{"orq", "日期", "111000000000", "0123456789ab"};
    Shortcut time{"osj", "时间", "111000000", "012345678"};
    Shortcut timestamp{"ots", "时间戳", {}, {}};

    const Shortcut *forPlugin(std::string_view id) const {
        if (id == "pinyin.date") return &date;
        if (id == "pinyin.time") return &time;
        if (id == "pinyin.timestamp") return &timestamp;
        return nullptr;
    }
    bool read(const fs::path &path);
};

bool validId(std::string_view id) {
    constexpr std::string_view chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
    return !id.empty() && id.size() <= 64 && chars.find(id.front()) != chars.npos &&
           std::all_of(id.begin(), id.end(), [chars](char c) {
               return chars.find(c) != chars.npos || c == '.' || c == '_' || c == '-';
           });
}

// All allocating Lua operations (even pushing input) are inside lua_pcall.
// Its C trampolines contain no owning C++ locals: Lua errors use longjmp.
class Plugin {
  public:
    struct Entry {
        Plugin *owner;
        int index;
        std::string kind, key, callback, leading;
        int order = 0;
    };
    std::vector<Entry> entries;

    std::string init(std::string_view source, const Shortcut *options) {
        if (source.empty() || source.size() > MaxBytes || source.find('\0') != source.npos)
            return "Invalid Lua source size or content";
        if (source.starts_with("\xef\xbb\xbf")) source.remove_prefix(3);
#if LUA_VERSION_NUM >= 505
        state_.reset(lua_newstate(allocate, this, luaL_makeseed(nullptr)));
#else
        state_.reset(lua_newstate(allocate, this));
#endif
        auto *L = state_.get();
        if (!L) return "Lua memory limit";
        input_ = source;
        options_ = options;
        const auto start = threadCpuTime();
        if (!start) return "Lua CPU clock unavailable";
        deadline_ = *start + 50ms;
        remaining_ = 500000;
        lua_sethook(L, hook, LUA_MASKCOUNT, 250);
        lua_pushcfunction(L, initialize);
        const int status = lua_pcall(L, 0, 2, 0);
        options_ = nullptr;
        input_ = {};
        const auto now = threadCpuTime();
        if (status != LUA_OK || !now || *now > deadline_) {
            if (status == LUA_ERRMEM) return "Lua memory limit";
            if (expired_ || !now || *now > deadline_) return "Lua initialization timeout";
            // Return bounded ASCII only. Lua errors may contain arbitrary bytes.
            std::string error = "Lua initialization failed";
            if (lua_type(L, -1) == LUA_TSTRING) {
                size_t len;
                auto *message = lua_tolstring(L, -1, &len);
                error += ": ";
                for (size_t i = 0; i < std::min<size_t>(len, 160); ++i)
                    error += message[i] >= 32 && message[i] < 127 ? message[i] : '?';
            }
            return error;
        }
        // The trusted wrapper produced a bounded array of plain strings.
        for (int i = 1, n = static_cast<int>(lua_rawlen(L, 2)); i <= n; ++i) {
            lua_rawgeti(L, 2, i);
            entries.push_back({this, i, field(1), field(2), field(3), field(4)});
            lua_pop(L, 1);
        }
        lua_settop(L, 1); // keep invoke
        return {};
    }

    void resetBudget() {
        budget_ = 5ms;
        remaining_ = 100000;
    }

    bool invoke(int index, std::string_view input, std::string_view method, Result &out, bool quick) {
        if (expired_) return false;
        auto *L = state_.get();
        const auto start = threadCpuTime();
        if (!start) {
            expired_ = true;
            return false;
        }
        input_ = input;
        method_ = method;
        deadline_ = *start + budget_;
        lua_pushcfunction(L, dispatch);
        lua_pushvalue(L, 1);
        lua_pushinteger(L, index);
        const auto status = lua_pcall(L, 2, 1, 0);
        input_ = method_ = {};
        const auto end = threadCpuTime();
        if (end) budget_ -= *end - *start;
        else expired_ = true;
        expired_ = expired_ || status == LUA_ERRMEM || budget_ <= CpuTime::zero();
        const bool ok = status == LUA_OK && !expired_;
        if (ok && lua_istable(L, 2)) {
            for (int i = 1, n = static_cast<int>(lua_rawlen(L, 2));
                 i <= n && out.items.size() < MaxResults; ++i) {
                lua_rawgeti(L, 2, i);
                lua_rawgeti(L, -1, 3);
                const bool suggest = lua_toboolean(L, -1);
                lua_pop(L, 1);
                if (quick || !suggest) {
                    auto value = field(1);
                    if (std::none_of(out.items.begin(), out.items.end(),
                                     [&](const auto &item) { return item.text == value; }))
                        out.items.push_back({std::move(value), field(2), suggest});
                }
                lua_pop(L, 1);
            }
        }
        lua_settop(L, 1);
        return ok;
    }

  private:
    size_t used_ = 0;
    CpuTime deadline_;
    CpuTime budget_{};
    int remaining_ = 0;
    bool expired_ = false;
    std::string_view input_, method_;
    const Shortcut *options_ = nullptr; // only during protected initialization
    std::unique_ptr<lua_State, decltype(&lua_close)> state_{nullptr, lua_close};

    std::string field(int index) {
        auto *L = state_.get();
        lua_rawgeti(L, -1, index);
        std::string value(lua_tostring(L, -1));
        lua_pop(L, 1);
        return value;
    }
    static void *allocate(void *ud, void *ptr, size_t oldSize, size_t newSize) {
        auto &used = static_cast<Plugin *>(ud)->used_;
        if (!ptr) oldSize = 0; // Lua can pass a type tag here.
        if (!newSize) {
            std::free(ptr);
            used -= oldSize;
            return nullptr;
        }
        if (newSize > MemoryLimit - (used - oldSize)) return nullptr;
        auto *next = std::realloc(ptr, newSize);
        if (next) used = used - oldSize + newSize;
        return next;
    }
    static Plugin &self(lua_State *L) {
        void *ud;
        lua_getallocf(L, &ud);
        return *static_cast<Plugin *>(ud);
    }
    static void hook(lua_State *L, lua_Debug *) {
        auto &plugin = self(L);
        const auto now = threadCpuTime();
        if ((plugin.remaining_ -= 250) <= 0 || !now || *now > plugin.deadline_) {
            plugin.expired_ = true;
            luaL_error(L, "Lua instruction/time limit");
        }
    }
    static int method(lua_State *L) {
        auto name = self(L).method_;
        lua_pushlstring(L, name.empty() ? "" : name.data(), name.size());
        return 1;
    }
    static int initialize(lua_State *L) {
        static const luaL_Reg libs[] = {{"_G", luaopen_base},       {"math", luaopen_math},
                                        {"string", luaopen_string}, {"utf8", luaopen_utf8},
                                        {"table", luaopen_table},   {"os", luaopen_os}};
        for (auto &lib : libs) {
            luaL_requiref(L, lib.name, lib.func, 1);
            lua_pop(L, 1);
        }
        if (luaL_loadbufferx(L, LuaSandbox, sizeof(LuaSandbox) - 1, "=sandbox", "t"))
            return lua_error(L);
        lua_pushcfunction(L, method);
        const auto *options = self(L).options_;
        if (options && !options->formats.empty()) {
            lua_pushlstring(L, options->formats.data(), options->formats.size());
            lua_pushboolean(L, options->prefix);
            lua_pushlstring(L, options->order.data(), options->order.size());
            lua_call(L, 4, 3);
        } else {
            lua_call(L, 1, 3);
        }
        // The sandbox returned env, finish, invoke.
        auto source = self(L).input_;
        if (luaL_loadbufferx(L, source.data(), source.size(), "=plugin", "t")) return lua_error(L);
        lua_pushvalue(L, 1);
        if (!lua_setupvalue(L, -2, 1)) return luaL_error(L, "Missing Lua environment");
        lua_call(L, 0, 0);
        lua_pushvalue(L, 2);
        lua_call(L, 0, 1);
        return 2; // invoke, entries
    }
    static int dispatch(lua_State *L) {
        auto input = self(L).input_;
        lua_pushlstring(L, input.data(), input.size());
        lua_call(L, 2, 1);
        return 1;
    }
};

std::optional<std::string> readFile(const fs::path &path, size_t limit) {
    std::error_code ec;
    if (!fs::is_regular_file(fs::symlink_status(path, ec))) return {};
    auto size = fs::file_size(path, ec);
    if (ec || size > limit) return {};
    std::ifstream file(path, std::ios::binary);
    std::string bytes(size, '\0');
    if (!file.read(bytes.data(), size) || file.peek() != EOF) return {};
    return bytes;
}

bool DateTimeConfig::read(const fs::path &path) {
    std::error_code ec;
    if (fs::symlink_status(path, ec).type() == fs::file_type::not_found) return true;
    const auto bytes = readFile(path, 256);
    if (!bytes) return false;
    std::string_view data(*bytes);
    auto consume = [&](std::string_view value) {
        if (!data.starts_with(value)) return false;
        data.remove_prefix(value.size());
        return true;
    };
    std::set<std::string_view> codes;
    auto code = [&](Shortcut &entry, char separator) {
        auto end = data.find(separator);
        if (end > 32) return false;
        auto value = data.substr(0, end);
        if (value.find_first_not_of("abcdefghijklmnopqrstuvwxyz") != value.npos ||
            (!value.empty() && !codes.insert(value).second)) return false;
        entry.code = value;
        data.remove_prefix(end + 1);
        return true;
    };
    auto mask = [&](Shortcut &entry) {
        auto value = data.substr(0, entry.formats.size());
        if (value.size() != entry.formats.size() || value.find_first_not_of("01") != value.npos ||
            value.find('1') == value.npos) return false;
        entry.formats = value;
        data.remove_prefix(value.size());
        return true;
    };
    if (!consume("date\t") || !code(date, '\t') || !mask(date) || !consume("\ntime\t") ||
        !code(time, '\t') || !mask(time) || !consume("\t")) return false;
    time.prefix = consume("1");
    if (!time.prefix && !consume("0")) return false;
    if (!consume("\ntimestamp\t") || !code(timestamp, '\n')) return false;
    if (data.empty()) return true;
    bool changed = false;
    auto order = [&](Shortcut &entry) {
        auto value = data.substr(0, entry.order.size());
        if (!std::is_permutation(value.begin(), value.end(), entry.order.begin(), entry.order.end()))
            return false;
        changed |= value != entry.order;
        entry.order = value;
        data.remove_prefix(value.size());
        return true;
    };
    return consume("order\t") && order(date) && consume("\t") && order(time) &&
           consume("\n") && data.empty() && changed;
}

struct Manifest {
    std::map<std::string, std::string, std::less<>> active;
    std::string suffix;
    bool read(const fs::path &path) {
        std::error_code ec;
        if (fs::symlink_status(path, ec).type() == fs::file_type::not_found) return true;
        const auto bytes = readFile(path, 33 + 130 * MaxPlugins);
        if (!bytes) return false;
        std::string_view data(*bytes);
        auto hex = [](std::string_view s) { return s.find_first_not_of("0123456789abcdef") == s.npos; };
        if (data.size() < 33 || data[32] != '\n' || !hex(data.substr(0, 32))) return false;
        suffix = ":" + std::string(data.substr(0, 32));
        data.remove_prefix(33);
        while (!data.empty()) {
            auto end = data.find('\n');
            if (end == data.npos || end < 66 || data[end - 65] != '\t' || active.size() == MaxPlugins)
                return false;
            auto id = data.substr(0, end - 65);
            auto digest = data.substr(end - 64, 64);
            if (!validId(id) || !hex(digest) || (!active.empty() && id <= active.rbegin()->first))
                return false;
            active.emplace(id, digest);
            data.remove_prefix(end + 1);
        }
        return true;
    }
};
} // namespace

std::string validate(std::string_view id, std::string_view source) {
    if (!validId(id)) return "Invalid Lua plugin ID";
    return Plugin().init(source, DateTimeConfig{}.forPlugin(id));
}

struct Runtime::Registry {
    using Entry = Plugin::Entry;
    struct Index {
        std::map<std::string, std::vector<const Entry *>, std::less<>> exact;
        std::vector<const Entry *> patterns;

        void add(const Entry &entry) {
            if (entry.key.starts_with('*') || entry.key.ends_with('*'))
                patterns.push_back(&entry);
            else
                exact[entry.key].push_back(&entry);
        }

        Result match(std::string_view text, std::string_view method, bool quick) const {
            if (text.empty() || text.size() > 512) return {};
            const auto found = exact.find(text);
            if (found == exact.end() && patterns.empty()) return {};
            std::vector<const Entry *> matches;
            if (found != exact.end()) matches = found->second;
            for (const auto *entry : patterns) {
                std::string_view pattern(entry->key);
                if (pattern.starts_with('*') ? text.ends_with(pattern.substr(1))
                                             : text.starts_with(pattern.substr(0, pattern.size() - 1)))
                    matches.push_back(entry);
            }
            if (!patterns.empty()) {
                std::sort(matches.begin(), matches.end(),
                          [](auto *a, auto *b) { return a->order < b->order; });
            }
            return dispatch(matches, text, method, quick);
        }

        static Result dispatch(const std::vector<const Entry *> &matches, std::string_view text,
                               std::string_view method, bool quick) {
            Result result;
            // A plugin cannot multiply its budget by registering more callbacks.
            // Entries belonging to one plugin are adjacent in registration order.
            Plugin *owner = nullptr;
            std::set<std::string_view> called;
            for (const auto *entry : matches) {
                if (result.items.size() >= MaxResults) break;
                if (owner != entry->owner) {
                    owner = entry->owner;
                    owner->resetBudget();
                    called.clear();
                }
                if (called.emplace(entry->callback).second)
                    entry->owner->invoke(entry->index, text, method, result, quick);
            }
            return result;
        }
    } inputs, candidates;
    std::vector<std::unique_ptr<Plugin>> plugins;
    std::map<std::string, const Entry *, std::less<>> commands;
    std::map<std::string, std::vector<const Entry *>, std::less<>> codes;
    int order = 0;

    bool add(std::string_view source, const Shortcut *shortcut) {
        auto plugin = std::make_unique<Plugin>();
        if (!plugin->init(source, shortcut).empty()) return false;
        for (const auto &entry : plugin->entries) {
            if (entry.kind == "command" && commands.contains(entry.key)) return false;
        }
        for (auto &entry : plugin->entries) {
            entry.order = order++;
            if (entry.kind == "command")
                commands.emplace(entry.key, &entry);
            else
                (entry.kind == "input" ? inputs : candidates).add(entry);
            if (shortcut && !shortcut->code.empty() && entry.kind == "candidate" &&
                entry.key == shortcut->trigger)
                codes[shortcut->code].push_back(&entry);
        }
        plugins.push_back(std::move(plugin));
        return true;
    }
};

Runtime::Runtime(fs::path dataDir, fs::path configDir, Verify verify)
    : registry_(std::make_unique<Registry>()), dataDir_(std::move(dataDir)),
      configDir_(std::move(configDir)), verify_(verify) {}
Runtime::~Runtime() = default;

std::string Runtime::reload() {
    const bool coldStart = std::exchange(coldStart_, false);
    const auto users = dataDir_ / "lua-plugins";
    const auto builtins = dataDir_ / "usr/share/fcitx5/lua/imeapi/extensions";
    Manifest manifest;
    bool complete = manifest.read(users / "active.tsv");
    if (!complete) manifest = {};
    DateTimeConfig settings;
    if (!settings.read(users / "datetime.tsv")) {
        if (!coldStart) return {};
        // A partial cold start keeps ordinary triggers with default formats,
        // but must not dispatch any unverified shortcut, even a default one.
        complete = false;
        settings = {};
        settings.date.code.clear();
        settings.time.code.clear();
        settings.timestamp.code.clear();
    }
    std::string bits;
    auto next = std::make_unique<Registry>();
    auto load = [&](const std::string &id, bool builtin) {
        const auto active = manifest.active.find(id);
        const bool imported = active != manifest.active.end();
        std::error_code ec;
        const auto marker = fs::status(configDir_ / "lua/disabled" / (id + ".disabled"), ec);
        if (ec && marker.type() != fs::file_type::not_found) return false;
        const bool disabled = fs::is_regular_file(marker);
        if (builtin) bits += disabled ? '0' : '1';
        if (disabled) return !imported; // never execute even a stale manifest entry
        const auto source =
            readFile(imported ? users / (id + "." + active->second + ".lua") : builtins / (id + ".lua"),
                     MaxBytes);
        if (!source || (imported && !verify_(*source, active->second))) return false;
        return next->add(*source, settings.forPlugin(id));
    };
    for (auto builtin : Builtins) complete &= load(std::string(builtin), true);
    for (const auto &[id, digest] : manifest.active) {
        if (std::find(std::begin(Builtins), std::end(Builtins), id) == std::end(Builtins))
            complete &= load(id, false);
    }
    // Input may arrive before Android can roll back a rejected manifest.
    if (!complete && !coldStart) return {};
    auto snapshot = complete ? bits + manifest.suffix : std::string();
    registry_ = std::move(next);
    return snapshot;
}

Result Runtime::candidate(std::string_view text, std::string_view method) {
    return registry_->candidates.match(text, method, false);
}

Result Runtime::codeTrigger(std::string_view code, std::string_view method) {
    const auto it = registry_->codes.find(code);
    if (it == registry_->codes.end()) return {};
    // Only the selected plugin's literal registration sees the Chinese trigger.
    return Registry::Index::dispatch(it->second, it->second.front()->key, method, false);
}

Result Runtime::quickPhrase(std::string_view input, std::string_view method) {
    if (input.size() > 512) return {};
    auto it = registry_->commands.find(input.substr(0, 2));
    if (it == registry_->commands.end()) return registry_->inputs.match(input, method, true);
    Result result;
    const auto &entry = *it->second;
    entry.owner->resetBudget();
    if (entry.owner->invoke(entry.index, input.substr(2), method, result, true)) {
        result.command = true;
        result.leading = entry.leading;
    }
    return result;
}
} // namespace androidlua
