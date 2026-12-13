-- @id example.greeting
-- @name 问候语
-- @version 1.0.0
-- @api 1
-- @author Fcitx5 for Android Contributors
-- @description 输入“你好”或“您好”可选问候语，也可使用 QuickPhrase 的 hi 命令。
-- SPDX-License-Identifier: LGPL-2.1-or-later

function greeting(input)
    local name = fcitx.currentInputMethod()
    if name ~= "pinyin" and name ~= "shuangpin" and name:sub(1, 10) ~= "shuangpin-" then
        return nil
    end
    return {input .. "！", "很高兴见到你。"}
end

function hello(suffix)
    if suffix == "" then
        return {{suggest = "朋友", help = "填入称呼"}}
    end
    return "你好，" .. suffix .. "！"
end

ime.register_trigger("greeting", "问候语", {"hello", "greet"}, {"你好", "您好"})
ime.register_command("hi", "hello", "向某人问好", "digit", "hi朋友")
