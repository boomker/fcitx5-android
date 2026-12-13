# Android Lua 插件开发指南（API 1）

[问候语示例](../samples/lua/greeting.lua) 位于 `samples/lua/`，不会随应用自动启用。在插件页的 Lua 管理菜单中添加这份 `.lua` 文件。用全拼或双拼打出候选“你好”“您好”，检查是否出现问候语。也可在 QuickPhrase 中试 `hi朋友`，应得到“你好，朋友！”。

## 新插件和内置覆盖

每个插件使用单个 UTF-8 文本文件，扩展名为 `.lua`，文件最大 256 KiB。把元数据放在文件开头，每项一行，值不能为空，键不能重复。`author`、`description` 可以省略。

```lua
-- @id my.example.weekday
-- @name 星期
-- @version 1.0.0
-- @api 1
-- @author Example
-- @description 在“星期”和“周几”后追加今天是星期几

local weekdays = {"星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六"}
function today(input)
    return weekdays[os.date("*t").wday]
end
ime.register_trigger("today", "显示星期", {}, {"星期", "周几"})
```

ID 区分大小写，格式为 `^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$`。新插件使用独立的 ID。升级时保持 ID 不变，变更 `version`，在管理页确认替换。导出内置源码后可以保留原 ID 再导入对应条目，修改和分发时请保留原有许可和署名。

| 内置 ID | 拼音候选触发词 | QuickPhrase 示例 |
| --- | --- | --- |
| `pinyin.date` | 日期 | `rq2024-02-29` |
| `pinyin.time` | 时间 | `sj09:05` |
| `pinyin.symbol` | 无 | `fhjt` |

同一 ID 只会加载一个版本。禁用内置覆盖会同时停用原版。选择“恢复内置”可删除自定义版本并保留开关状态。第三方插件可以单独停用或卸载。只通过管理页导入，运行时不会扫描用户扩展目录。

## 注册与回调

在文件顶层完成注册。回调名使用字符串，初始化结束前对应的全局函数必须存在。辅助函数和常量建议声明为 `local`。初始化阶段读取 `fcitx.currentInputMethod()` 会得到空字符串，请在回调中判断输入法。

* `ime.register_trigger("回调名", "说明", QuickPhrase输入列表, 拼音候选列表)` 的两个列表都可以包含多个字符串，至少填一个。使用连续数组，空列表写 `{}` 或 `nil`。支持精确匹配、`"前缀*"` 和 `"*后缀"`。回调收到完整触发文本。拼音只对引擎前排候选触发，返回内容仍由引擎作为该候选的 Lua 子项展示。
* `ime.register_command("hi", "回调名", "说明", "digit", "帮助")` 注册一个两字节命令，建议使用两个 ASCII 字母。回调收到去掉命令的剩余输入，可能为空。命令优先于输入列表。选词方式可省略，或用 `alpha`、`digit`、`none`。已启用插件的命令必须唯一，冲突会使本次应用失败。
* 返回 `nil` 代表无结果。可返回单个字符串、数字，或由它们构成的连续数组。QuickPhrase 数组还支持 `{suggest = "朋友", help = "填入称呼"}` 这样的元素，选中后填入缓冲区，`help` 可省略。拼音候选会忽略这类填充项。
* 同词可以由多个插件处理。先按上表顺序处理内置条目或其覆盖，再按第三方 ID 的 ASCII 顺序处理。同一插件按注册顺序，同一回调名命中多次仅调用一次。按结果文本去重，保留第一次出现的位置和展示方式。

## 运行环境与限制

输入法冷启动时，部分插件加载失败仍可使用其他已成功注册的插件。运行中重载时，只有全部加载成功才会一起切换候选和命令。如果重载失败，原有候选和命令继续生效。

每个插件有独立的 Lua 状态。校验会在临时环境运行初始化，真正启用及重载时会重新初始化。不要依赖全局变量跨重载保存，也不要在脚本中写入个人信息。任意脚本都可能返回不符合预期的候选，请只安装可信来源的插件。

可直接使用 `fcitx.currentInputMethod()`、上面的两个 `ime` 注册函数，以及以下 Lua 功能。

* 基础函数 `assert`、`error`、`ipairs`、`pairs`、`next`、`type`、`tonumber`、`tostring`、`select`，以及 `math`、`utf8`。
* `string.byte/char/sub/len/lower/upper/reverse/format/rep/find`。`find` 始终按字面搜索，输入最多 4096 字节，查找串最多 96 字节。`format` 格式串最多 128 字节，`rep` 限制重复次数与大小。没有模式匹配。
* `table.concat/insert/remove` 和 `os.date/time/difftime`。`os.date` 格式串最多 128 字节。

不提供 `require`、包加载、文件读写、系统命令、网络、环境变量、调试、协程、动态加载、剪贴板或直接上屏接口。请使用普通 Lua 文本，字节码无法加载。

当前实现最多同时启用 32 个用户版本（含内置覆盖）。每个插件使用最多 2 MiB Lua 堆，最多注册 128 个触发词和命令合计条目。触发词和回调名各限 96 字节。初始化预算为 50 ms 或 50 万条 Lua 指令，每次匹配中同一插件的回调合计预算为 5 ms 或 10 万条指令。时间检查在指令钩子和调用边界进行，不能在 C 函数内部抢占。超时或耗尽内存会暂停该插件，重载后重新初始化。一般回调错误会丢弃该次输出。

输入最多 512 字节。每个回调最多读取前 64 项，每次匹配合计最多返回 64 项。每条候选、建议或帮助限 512 字节，文本必须是有效 UTF-8，不能包含 NUL。候选和建议不能为空。

## 仓库内回归

具备 CMake、C++20 编译器和 Lua 5.4 开发文件时，在仓库根目录运行以下命令。主机测试使用独立构建目录，无需启动 Android 引擎。

```sh
build=$(mktemp -d)
cmake -S app/src/test/cpp/luaplugins -B "$build"
cmake --build "$build"
ctest --test-dir "$build" --output-on-failure
addons=lib/fcitx5-chinese-addons/src/main/cpp/fcitx5-chinese-addons
lua "$addons/test/testpinyinlua.lua" "$addons/im/pinyin"
```
