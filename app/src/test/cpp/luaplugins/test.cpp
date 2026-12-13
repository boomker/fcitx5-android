// SPDX-License-Identifier: LGPL-2.1-or-later
#include "runtime.h"
#include <cassert>
#include <stdlib.h>
#include <fstream>
#include <iostream>
#include <map>
#include <unistd.h>

using namespace androidlua;
namespace fs = std::filesystem;

std::string read(const fs::path &path) {
    std::ifstream file(path);
    assert(file.good());
    return {std::istreambuf_iterator<char>(file), {}};
}

int main(int argc, char **argv) {
    assert(argc == 2);
    const fs::path root(argv[1]);
    const auto builtin =
        root / "lib/fcitx5-chinese-addons/src/main/cpp/fcitx5-chinese-addons/im/pinyin";
    char directory[] = "test-data-XXXXXX";
    const auto *created = mkdtemp(directory);
    assert(created);
    const fs::path data = fs::absolute(created);
    const auto users = data / "lua-plugins";
    auto assets = data / "usr/share/fcitx5/lua/imeapi/extensions";
    auto config = data / "config";
    auto markers = config / "lua/disabled";
    for (auto dir : {users, assets, markers}) fs::create_directories(dir);
    for (std::string id : {"pinyin.date", "pinyin.time", "pinyin.symbol"}) {
        auto name = id + ".lua";
        auto error = validate(id, read(builtin / name));
        if (!error.empty()) std::cerr << error << '\n';
        assert(error.empty());
        fs::copy_file(builtin / name, assets / name);
    }
    const std::string token(32, 'a');
    const std::string digest(64, 'b');
    const auto manifest = users / "active.tsv";
    auto install = [&](const std::map<std::string, std::string> &plugins) {
        std::ofstream active(manifest);
        active << token << '\n';
        for (const auto &[id, source] : plugins) {
            std::ofstream(users / (id + "." + digest + ".lua")) << source;
            active << id << '\t' << digest << '\n';
        }
    };
    auto verify = [](std::string_view source, std::string_view sha) {
        return sha == std::string(64, 'b') && source != "corrupted";
    };
    Runtime runtime(data, config, verify);
    assert(runtime.reload() == "111");
    assert(runtime.candidate("日期", "pinyin").items.size() == 3);
    assert(runtime.candidate("日期", "rime").items.empty());
    assert(runtime.candidate("时间", "shuangpin-custom").items.size() == 3);
    assert(runtime.quickPhrase("fh", "pinyin").items[0].suggest);
    assert(runtime.quickPhrase("fhjt", "shuangpin").items.size() == 8);
    assert(runtime.quickPhrase("sj09:05", "pinyin").items[0].text == "09:05");
    assert(runtime.quickPhrase("rq2024-02-29", "pinyin").items[0].text == "2024-02-29");
    for (int mask = 0; mask < 8; ++mask) {
        std::string bits;
        int bit = 1;
        for (std::string id : {"pinyin.date", "pinyin.time", "pinyin.symbol"}) {
            auto marker = markers / (id + ".disabled");
            if (mask & bit)
                fs::remove(marker);
            else
                std::ofstream(marker).close();
            bits += mask & bit ? '1' : '0';
            bit *= 2;
        }
        assert(runtime.reload() == bits);
        assert(runtime.quickPhrase("rq", "pinyin").command == bool(mask & 1));
        assert(runtime.quickPhrase("sj", "pinyin").command == bool(mask & 2));
        assert(runtime.quickPhrase("fh", "pinyin").command == bool(mask & 4));
    }
    install({{"pinyin.date", read(builtin / "pinyin.date.lua")},
             {"pinyin.time", read(builtin / "pinyin.time.lua")},
             {"pinyin.symbol", read(builtin / "pinyin.symbol.lua")}});
    assert(runtime.reload() == "111:" + token);
    assert(runtime.candidate("日期", "pinyin").items.size() == 3);
    assert(runtime.quickPhrase("fhjt", "shuangpin").items.size() == 8);
    assert(runtime.quickPhrase("sj09:05", "pinyin").items[0].text == "09:05");
    // The guide's minimal example must work verbatim in the restricted state.
    auto guide = read(root / "docs/LUA_PLUGINS.md");
    const auto begin = guide.find("```lua\n") + 7;
    install({{"my.example.weekday", guide.substr(begin, guide.find("```", begin) - begin)}});
    assert(runtime.reload() == "111:" + token);
    assert(runtime.candidate("星期", "pinyin").items.size() == 1);
    // Replace a builtin, then disable it and restore the original asset.
    const std::string custom = R"(
        function date() return "custom date" end
        ime.register_command("rq", "date")
        ime.register_trigger("date", "", {}, {"日期"})
    )";
    install({{"pinyin.date", custom}});
    assert(runtime.reload() == "111:" + token);
    auto dates = runtime.candidate("日期", "pinyin").items;
    assert(dates.size() == 1 && dates.front().text == "custom date");
    assert(runtime.quickPhrase("rq", "pinyin").items.front().text == "custom date");
    const auto sample = read(root / "samples/lua/greeting.lua");
    {
        // Dropping the override restores the built-in rq command, which conflicts
        // with z.collision. Check dispatch *before* Android can roll back the files.
        install({{"example.greeting", sample}, {"z.collision", custom}});
        assert(runtime.reload().empty());
        dates = runtime.candidate("日期", "pinyin").items;
        assert(dates.size() == 1 && dates.front().text == "custom date");
        const auto command = runtime.quickPhrase("rq", "pinyin");
        assert(command.command && command.items.size() == 1 && command.items.front().text == "custom date");
        assert(runtime.candidate("你好", "pinyin").items.empty());
        assert(!runtime.quickPhrase("hi", "pinyin").command);

        // With no prior registry, the same manifest still gets the healthy entries.
        Runtime cold(data, config, verify);
        assert(cold.reload().empty());
        assert(cold.candidate("日期", "pinyin").items.size() == 3);
        assert(cold.candidate("你好", "pinyin").items.size() == 2);
        assert(cold.quickPhrase("hi", "pinyin").command);
        install({{"z.collision", custom}});
        assert(cold.reload().empty());
        assert(cold.quickPhrase("hi", "pinyin").command);

        install({{"example.greeting", sample}});
        assert(runtime.reload() == "111:" + token);
        assert(runtime.candidate("日期", "pinyin").items.size() == 3);
        assert(runtime.quickPhrase("rq2024-02-29", "pinyin").items.front().text == "2024-02-29");
        assert(runtime.candidate("你好", "pinyin").items.size() == 2);
        assert(runtime.quickPhrase("hi", "pinyin").command);
        install({{"pinyin.date", custom}});
        assert(cold.reload() == "111:" + token);
        assert(!cold.quickPhrase("hi", "pinyin").command);
        assert(cold.quickPhrase("rq", "pinyin").items.front().text == "custom date");
        assert(runtime.reload() == "111:" + token);
    }
    std::ofstream(markers / "pinyin.date.disabled").close();
    assert(runtime.reload().empty()); // marker and manifest must agree before switching
    assert(runtime.candidate("日期", "pinyin").items.front().text == "custom date");
    Runtime disabled(data, config, verify);
    assert(disabled.reload().empty());
    assert(disabled.candidate("日期", "pinyin").items.empty());
    install({});
    assert(runtime.reload() == "011:" + token);
    assert(runtime.candidate("日期", "pinyin").items.empty());
    assert(!runtime.quickPhrase("rq", "pinyin").command);
    fs::remove(markers / "pinyin.date.disabled");
    assert(runtime.reload() == "111:" + token);
    assert(runtime.candidate("日期", "pinyin").items.size() == 3);

    const std::string second = R"(
        assert(greeting == nil and hello == nil)
        function greeting(s) return {s .. "！", "third", "third"} end
        ime.register_trigger("greeting", "", {"z", "hello"}, {"*好", "你好", "您好"})
    )";
    install({{"example.greeting", sample}, {"z.last", second}});
    assert(runtime.reload() == "111:" + token);
    for (auto word : {"你好", "您好"}) {
        auto values = runtime.candidate(word, "shuangpin-shoudao").items;
        assert(values.size() == 3 && values[0].text == std::string(word) + "！");
        assert(values[1].text == "很高兴见到你。" && values[2].text == "third");
    }
    assert(runtime.quickPhrase("hello", "pinyin").items.size() == 3);
    assert(runtime.quickPhrase("greet", "pinyin").items.size() == 2);
    auto hi = runtime.quickPhrase("hi", "pinyin");
    assert(hi.command && hi.leading == "digit" && hi.items.front().suggest);
    assert(hi.items.front().help == "填入称呼");
    assert(runtime.quickPhrase("hi朋友", "pinyin").items.front().text == "你好，朋友！");
    assert(runtime.candidate("日期", "pinyin").items.size() == 3);
    // Conflicting third-party commands and damaged files also leave dispatch intact.
    install({{"A", sample}, {"B", sample}});
    assert(runtime.candidate("你好", "pinyin").items.size() == 3);
    assert(runtime.reload().empty());
    assert(runtime.candidate("你好", "pinyin").items.size() == 3);
    install({{"A", "corrupted"}, {"B", sample}});
    assert(runtime.reload().empty());
    assert(runtime.candidate("你好", "pinyin").items.size() == 3);
    std::ofstream(manifest) << token << "\n../invalid\t" << digest << "\n";
    assert(runtime.reload().empty());
    assert(runtime.quickPhrase("hi", "pinyin").command);
    fs::remove(manifest);
    assert(runtime.reload() == "111");
    assert(!runtime.quickPhrase("hi", "pinyin").command);

    assert(validate("../a", sample).size());
    assert(validate("id", std::string(MaxBytes + 1, ' ')).size());
    assert(validate("id", "\xef\xbb\xbf" + sample).empty());
    assert(validate("id", "\x1bLua").size());
    for (auto invalid :
         {"this isn't Lua", "return 1", "error('bad')", "while true do end",
          "local t = {} for i = 1, 100 do t[i] = string.rep('a', 65536) end",
          "ime.register_command('x', 'f')", "ime.register_command('ok', 'missing')",
          "function f() end ime.register_command('ok','f') ime.register_command('ok','f')",
          "function f() end ime.register_trigger('f', '', {}, {})",
          "function f() end ime.register_trigger('f', '', {}, {1})",
          "function f() end for i = 1, 129 do ime.register_trigger('f','',{}, {'a'}) end"}) {
        assert(!validate("id", invalid).empty());
    }
    install({{"A", "while true do end"}, {"B", sample}});
    assert(runtime.reload().empty());
    assert(!runtime.quickPhrase("hi", "pinyin").command);
    Runtime timedOut(data, config, verify);
    assert(timedOut.reload().empty());
    assert(timedOut.quickPhrase("hi", "pinyin").command);
    std::ofstream(markers / "A.disabled").close();
    install({{"A", custom}, {"B", sample}});
    assert(runtime.reload().empty());
    assert(runtime.candidate("日期", "pinyin").items.size() == 3);
    fs::remove(markers / "A.disabled");
    const auto restricted = R"(
        assert(not io and not package and not require and not debug and not coroutine)
        assert(not load and not loadfile and not dofile and not collectgarbage and not _G)
        assert(not os.execute and not os.getenv and not os.remove and not os.rename)
        assert(not getmetatable and not setmetatable and not pcall and not xpcall)
        assert(not string.dump and not ("").dump and not ("").match)
        assert(not fcitx.standardPathLocate and not fcitx.commitString and not fcitx.currentProgram)
    )";
    assert(validate("id", restricted + sample).empty());
    assert(validate("id", "assert(fcitx.currentInputMethod() == '') " + sample).empty());
    assert(validate("id", "function f() end ime.register_trigger('f','',{}, {[2]='a'})").size());
    assert(validate("id", "function f() end ime.register_trigger('f','',{}, {x='a'})").size());
    for (std::string body : {"error('bad')", "while true do end", "return string.char(255)",
                             "return {false}", "return {{suggest = {}}}", "return string.rep('a',513)",
                             "local t = {} for i = 1, 100 do t[i] = string.rep('a', 65536) end",
                             "ime.register_command('xy','f')", "return os.getenv('HOME')"}) {
        auto broken = "function f() " + body + " end ime.register_trigger('f', '', {}, {'你好'})";
        install({{"A", broken}, {"B", sample}});
        assert(runtime.reload() == "111:" + token);
        assert(runtime.candidate("你好", "pinyin").items.size() == 2);
        assert(runtime.candidate("你好", "pinyin").items.size() == 2);
        assert(runtime.candidate("日期", "pinyin").items.size() == 3);
    }
    install({{"A", R"(
        function f()
            local t = {}
            for i = 1, 1000 do t[i] = i end
            return t
        end
        ime.register_trigger('f', '', {}, {'many'})
    )"}});
    assert(runtime.reload() == "111:" + token);
    assert(runtime.candidate("many", "pinyin").items.size() == 64);
    fs::remove_all(data);
    std::cout << "Lua runtime tests passed\n";
}
