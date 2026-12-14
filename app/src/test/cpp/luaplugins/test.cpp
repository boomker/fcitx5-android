// SPDX-License-Identifier: LGPL-2.1-or-later
#include "runtime.h"
#include "runtime_clock.h"
#include <cassert>
#include <chrono>
#include <stdlib.h>
#include <fstream>
#include <iostream>
#include <map>
#include <thread>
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
    // A scheduling pause longer than the 5 ms callback budget is not Lua work.
    const auto cpuStart = internal::threadCpuTime();
    assert(cpuStart);
    std::this_thread::sleep_for(std::chrono::milliseconds(30));
    const auto cpuEnd = internal::threadCpuTime();
    assert(cpuEnd && *cpuEnd >= *cpuStart && *cpuEnd - *cpuStart < std::chrono::milliseconds(5));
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
    for (std::string id : {"pinyin.date", "pinyin.time", "pinyin.symbol", "pinyin.timestamp"}) {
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
    assert(runtime.reload() == "1111");
    assert(runtime.candidate("日期", "pinyin").items.size() == 3);
    assert(runtime.candidate("日期", "rime").items.empty());
    assert(runtime.candidate("时间", "shuangpin-custom").items.size() == 3);
    assert(runtime.quickPhrase("fh", "pinyin").items[0].suggest);
    assert(runtime.quickPhrase("fhjt", "shuangpin").items.size() == 8);
    assert(runtime.quickPhrase("sj09:05", "pinyin").items[0].text == "09:05");
    assert(runtime.quickPhrase("rq2024-02-29", "pinyin").items[0].text == "2024-02-29");
    // A genuinely runaway callback must stay suspended until reload. A second
    // invocation would otherwise succeed because the first one set `called`.
    install({{"pinyin.symbol", R"(
        local called = false
        function symbols()
            if called then return "unexpected retry" end
            called = true
            while true do end
        end
        ime.register_command("fh", "symbols")
    )"}});
    assert(runtime.reload() == "1111:" + token);
    assert(!runtime.quickPhrase("fh", "shuangpin-xiaohe").command);
    assert(!runtime.quickPhrase("fh", "shuangpin-xiaohe").command);
    assert(runtime.quickPhrase("sj09:05", "pinyin").command);
    fs::remove(manifest);
    assert(runtime.reload() == "1111");
    const auto symbols = runtime.quickPhrase("fh", "shuangpin-xiaohe");
    assert(symbols.command && symbols.items.size() == 9);
    assert(symbols.items.front().text == "sx" && symbols.items.back().text == "jt");
    assert(runtime.quickPhrase("fhjt", "shuangpin-xiaohe").items.size() == 8);
    for (auto method : {"pinyin", "shuangpin", "shuangpin-xiaohe", "shuangpin-ziranma"}) {
        assert(runtime.codeTrigger("orq", method).items.size() == 3);
        assert(runtime.codeTrigger("osj", method).items.size() == 3);
        const auto timestamp = runtime.codeTrigger("ots", method).items;
        assert(timestamp.size() == 1 && !timestamp[0].text.empty());
        assert(timestamp[0].text.find_first_not_of("0123456789") == std::string::npos);
    }
    for (auto code : {"", "o", "or", "orqq", "xOrq", "οrq", "x orq", "xorq", "Orq", "ORQ", "orq ",
                      "orq'", "o'rq", "or*", "*rq", "rq", "sj", "fh", "ts", "日期", "时间", "时间戳"})
        assert(runtime.codeTrigger(code, "pinyin").items.empty());
    assert(runtime.codeTrigger(std::string_view("orq\0", 4), "pinyin").items.empty());
    assert(runtime.codeTrigger("orq", "rime").items.empty());
    assert(runtime.quickPhrase("orq", "pinyin").items.empty());
    assert(runtime.quickPhrase("ots", "pinyin").items.empty());
    assert(!runtime.quickPhrase("ts", "pinyin").command);
    for (int mask = 0; mask < 16; ++mask) {
        std::string bits;
        int bit = 1;
        for (std::string id : {"pinyin.date", "pinyin.time", "pinyin.symbol", "pinyin.timestamp"}) {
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
        assert(!runtime.codeTrigger("orq", "pinyin").items.empty() == bool(mask & 1));
        assert(!runtime.codeTrigger("osj", "pinyin").items.empty() == bool(mask & 2));
        assert(!runtime.codeTrigger("ots", "pinyin").items.empty() == bool(mask & 8));
        assert(!runtime.candidate("时间戳", "pinyin").items.empty() == bool(mask & 8));
    }
    // Old manifests only list the three original overrides. The fourth stays bundled.
    install({{"pinyin.date", read(builtin / "pinyin.date.lua")},
             {"pinyin.time", read(builtin / "pinyin.time.lua")},
             {"pinyin.symbol", read(builtin / "pinyin.symbol.lua")}});
    assert(runtime.reload() == "1111:" + token);
    assert(runtime.candidate("日期", "pinyin").items.size() == 3);
    assert(runtime.quickPhrase("fhjt", "shuangpin").items.size() == 8);
    assert(runtime.quickPhrase("sj09:05", "pinyin").items[0].text == "09:05");
    assert(runtime.codeTrigger("ots", "pinyin").items.size() == 1);
    const auto settings = users / "datetime.tsv";
    const std::string configured = "date\tday\t000010000000\ntime\tclock\t100100000\t1\ntimestamp\t\n";
    std::ofstream(settings) << configured;
    assert(runtime.reload() == "1111:" + token);
    assert(runtime.codeTrigger("orq", "pinyin").items.empty());
    assert(runtime.codeTrigger("ots", "pinyin").items.empty());
    assert(runtime.candidate("时间戳", "pinyin").items.size() == 1);
    assert(runtime.candidate("日期", "pinyin").items.size() == 1);
    assert(runtime.quickPhrase("rq", "pinyin").items.size() == 1);
    assert(runtime.quickPhrase("rq2024-02-29", "pinyin").items.size() == 3);
    assert(runtime.quickPhrase("sj09:05", "pinyin").items.size() == 3);
    auto times = runtime.codeTrigger("clock", "shuangpin-xiaohe").items;
    assert(times.size() == 2 && times[0].text.find(' ') == 6);
    assert(times[1].text.ends_with(" AM") || times[1].text.ends_with(" PM"));
    // Maximum-length codes plus a single custom order exceed the old 160-byte limit.
    const std::string longDay(32, 'd'), longTime(32, 't');
    std::ofstream(settings) << "date\t" << longDay << "\t100000000001\ntime\t" << longTime
                            << "\t110000000\t0\ntimestamp\t" << std::string(32, 'x')
                            << "\norder\tb0123456789a\t012345678\n";
    assert(runtime.reload() == "1111:" + token);
    assert(runtime.codeTrigger(longDay, "pinyin").items.at(0).text.ends_with("秒"));
    assert(runtime.codeTrigger(longTime, "pinyin").items.at(0).text.at(2) == ':');
    const std::string selected = "date\tday\t110000000000\ntime\tclock\t110000000\t0\ntimestamp\t\n";
    install({});
    std::ofstream(settings) << selected << "order\t0123456789ab\t102345678\n";
    std::ofstream(markers / "pinyin.date.disabled").close();
    assert(runtime.reload() == "0111:" + token);
    assert(runtime.codeTrigger("day", "pinyin").items.empty());
    assert(runtime.candidate("日期", "pinyin").items.empty());
    assert(runtime.codeTrigger("clock", "pinyin").items.at(0).text.ends_with("分"));
    fs::remove(markers / "pinyin.date.disabled");
    const std::string ordered = selected + "order\t1023456789ab\t102345678\n";
    std::ofstream(settings) << ordered;
    assert(runtime.reload() == "1111:" + token);
    auto checkSettings = [&] {
        for (const auto &result : {runtime.codeTrigger("day", "shuangpin-xiaohe"),
                                   runtime.candidate("日期", "pinyin"), runtime.quickPhrase("rq", "pinyin")}) {
            assert(result.items.size() == 2 && result.items[0].text.ends_with("日") &&
                   result.items[1].text.at(4) == '-');
        }
        for (const auto &result : {runtime.codeTrigger("clock", "pinyin"),
                                   runtime.candidate("时间", "shuangpin"), runtime.quickPhrase("sj", "pinyin")}) {
            assert(result.items.size() == 2 && result.items[0].text.ends_with("分") &&
                   result.items[1].text.at(2) == ':');
        }
        assert(runtime.codeTrigger("orq", "pinyin").items.empty());
    };
    checkSettings();
    assert(runtime.quickPhrase("rq2024-02-29", "pinyin").items.at(0).text == "2024-02-29");
    assert(runtime.quickPhrase("sj09:05", "pinyin").items.at(0).text == "09:05");
    for (const auto &invalid : std::vector<std::string>{
             "", "\xef\xbb\xbf" + configured, configured + "\n", configured.substr(0, configured.size() - 1),
             "date\tday\t000010000000\ntime\tday\t100100000\t1\ntimestamp\t\n",
             "date\tday\t000010000000\ntime\tclock\t100100000\t1\ntimestamp\tday\n",
             "date\tday\t000010000000\ntime\tclock\t100100000\t1\ntimestamp\tclock\n",
             "date\tDAY\t000010000000\ntime\tclock\t100100000\t1\ntimestamp\t\n",
             "date\td*y\t000010000000\ntime\tclock\t100100000\t1\ntimestamp\t\n",
             "date\tday\t000000000000\ntime\tclock\t100100000\t1\ntimestamp\t\n",
             "date\tday\t10000000000\ntime\tclock\t100100000\t1\ntimestamp\t\n",
             "date\tday\t100000000000\ntime\tclock\t000000000\t1\ntimestamp\t\n",
             "date\tday\t100000000000\ntime\tclock\t100000002\t1\ntimestamp\t\n",
             "date\tday\t100000000000\ntime\tclock\t100000000\t2\ntimestamp\t\n",
             selected + "order\t0123456789ab\t012345678\n", // redundant default row
             selected + "order\t0123456789aa\t012345678\n",
             selected + "order\t0123456789AB\t012345678\n",
             selected + "order\t0123456789a\t102345678\n",
             selected + "order\t1023456789ab\t012345677\n",
             selected + "order\t0123456789ab\t012345679\n",
             selected + "order\t1023456789ab\t01234567\n",
             ordered.substr(0, ordered.size() - 1), ordered + "\n", ordered + "order\t1023456789ab\t102345678\n",
             ordered + std::string(257 - ordered.size(), 'x'),
             "date\tday\t100000000000\ntime\tclock\t100000000\t1\ntimestamp\t" + std::string(33, 'x') + "\n"}) {
        std::ofstream(settings) << invalid;
        checkSettings(); // dispatch does not re-read the edited file
        assert(runtime.reload().empty());
        checkSettings();
    }
    Runtime malformed(data, config, verify);
    assert(malformed.reload().empty());
    assert(malformed.codeTrigger("day", "pinyin").items.empty());
    assert(malformed.codeTrigger("orq", "pinyin").items.empty());
    assert(malformed.candidate("日期", "pinyin").items.size() == 3);
    std::ofstream(settings) << "date\t\t111111111111\ntime\t\t111111111\t0\ntimestamp\t" << std::string(32, 'x') << '\n';
    install({{"A", "error('failed')"}});
    assert(runtime.reload().empty());
    checkSettings();
    install({{"pinyin.timestamp", read(builtin / "pinyin.timestamp.lua")}});
    assert(runtime.reload() == "1111:" + token);
    assert(runtime.codeTrigger("day", "pinyin").items.empty());
    assert(runtime.codeTrigger("osj", "pinyin").items.empty());
    assert(runtime.codeTrigger(std::string(32, 'x'), "pinyin").items.size() == 1);
    assert(runtime.candidate("时间", "pinyin").items.size() == 9);
    // The two numeric Chinese variants coincide for two-digit months and days.
    const auto count = runtime.candidate("日期", "pinyin").items.size();
    assert(count >= 10 && count <= 12); // May also has identical short and long names
    fs::remove(settings);
    const std::string unrelated = R"(
        assert(ime.datetime_options == nil)
        local calls = 0
        function other(s) calls = calls + 1 return {s, calls} end
        ime.register_trigger('other', '', {}, {'日期','时间','时间戳','*'})
        ime.register_command('ts', 'other')
    )";
    install({{"other", unrelated}, {"pinyin.date", R"(
        local mask, prefix = ime.datetime_options()
        assert(mask == '111000000000' and not prefix)
        function exact(s) return {s, 'custom', 'custom', {suggest='skip'}} end
        function pattern(s) return 'pattern' end
        ime.register_trigger('exact', '', {}, {'日期', '日期'})
        ime.register_trigger('pattern', '', {}, {'日*', '*期'})
    )"}});
    assert(runtime.reload() == "1111:" + token);
    auto direct = runtime.codeTrigger("orq", "pinyin").items;
    assert(direct.size() == 2 && direct[0].text == "日期" && direct[1].text == "custom");
    assert(runtime.codeTrigger("ots", "pinyin").items.size() == 1);
    assert(runtime.quickPhrase("tsok", "pinyin").items.back().text == "1");
    assert(runtime.candidate("日期", "pinyin").items.size() == 4);
    install({{"other", unrelated}, {"pinyin.date", "function f() return 'no' end ime.register_trigger('f','',{}, {'日*'})"}});
    assert(runtime.reload() == "1111:" + token);
    assert(runtime.codeTrigger("orq", "pinyin").items.empty());
    // The guide's minimal example must work verbatim in the restricted state.
    auto guide = read(root / "docs/LUA_PLUGINS.md");
    const auto begin = guide.find("```lua\n") + 7;
    install({{"my.example.weekday", guide.substr(begin, guide.find("```", begin) - begin)}});
    assert(runtime.reload() == "1111:" + token);
    assert(runtime.candidate("星期", "pinyin").items.size() == 1);
    // Replace a builtin, then disable it and restore the original asset.
    const std::string custom = R"(
        function date() return "custom date" end
        ime.register_command("rq", "date")
        ime.register_trigger("date", "", {}, {"日期"})
    )";
    install({{"pinyin.date", custom}});
    assert(runtime.reload() == "1111:" + token);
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
        assert(runtime.reload() == "1111:" + token);
        assert(runtime.candidate("日期", "pinyin").items.size() == 3);
        assert(runtime.quickPhrase("rq2024-02-29", "pinyin").items.front().text == "2024-02-29");
        assert(runtime.candidate("你好", "pinyin").items.size() == 2);
        assert(runtime.quickPhrase("hi", "pinyin").command);
        install({{"pinyin.date", custom}});
        assert(cold.reload() == "1111:" + token);
        assert(!cold.quickPhrase("hi", "pinyin").command);
        assert(cold.quickPhrase("rq", "pinyin").items.front().text == "custom date");
        assert(runtime.reload() == "1111:" + token);
    }
    std::ofstream(markers / "pinyin.date.disabled").close();
    assert(runtime.reload().empty()); // marker and manifest must agree before switching
    assert(runtime.candidate("日期", "pinyin").items.front().text == "custom date");
    Runtime disabled(data, config, verify);
    assert(disabled.reload().empty());
    assert(disabled.candidate("日期", "pinyin").items.empty());
    install({});
    assert(runtime.reload() == "0111:" + token);
    assert(runtime.candidate("日期", "pinyin").items.empty());
    assert(!runtime.quickPhrase("rq", "pinyin").command);
    fs::remove(markers / "pinyin.date.disabled");
    assert(runtime.reload() == "1111:" + token);
    assert(runtime.candidate("日期", "pinyin").items.size() == 3);

    const std::string second = R"(
        assert(greeting == nil and hello == nil)
        function greeting(s) return {s .. "！", "third", "third"} end
        ime.register_trigger("greeting", "", {"z", "hello"}, {"*好", "你好", "您好"})
    )";
    install({{"example.greeting", sample}, {"z.last", second}});
    assert(runtime.reload() == "1111:" + token);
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
    assert(runtime.reload() == "1111");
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
        assert(runtime.reload() == "1111:" + token);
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
    assert(runtime.reload() == "1111:" + token);
    assert(runtime.candidate("many", "pinyin").items.size() == 64);
    fs::remove_all(data);
    std::cout << "Lua runtime tests passed\n";
}
