-- SPDX-License-Identifier: LGPL-2.1-or-later
-- Compiled into native-lib. Keep the VM globals and all registry state private.
local currentInputMethod, formats, prefix, order = ...
local registrations, sealed = {}, false
local commands = {}
local ime = {}
if formats then
    function ime.datetime_options() return formats, prefix, order end
end
local validUtf8 = utf8.len
local function text(s, limit)
    assert(type(s) == 'string' and #s > 0 and #s <= limit and
           not string.find(s, '\0', 1, true) and validUtf8(s), 'invalid string')
    return s
end
local function add(kind, key, name, leading)
    assert(not sealed, 'registration closed')
    assert(#registrations < 128, 'too many registrations')
    registrations[#registrations + 1] = {kind, text(key, 96), text(name, 96), leading or ''}
end
function ime.register_command(key, name, description, leading, help)
    assert(#text(key, 2) == 2 and not commands[key], 'invalid or duplicate command')
    assert(leading == nil or leading == 'digit' or leading == 'alpha' or leading == 'none', 'invalid leading')
    add('command', key, name, leading)
    commands[key] = true
end
function ime.register_trigger(name, description, inputs, candidates)
    local start = #registrations
    local function append(kind, keys)
        if keys == nil then return end
        assert(type(keys) == 'table', 'expected trigger list')
        local n = 0
        for key in pairs(keys) do
            n = n + 1
            assert(type(key) == 'number' and key % 1 == 0 and key > 0 and key <= 128, 'invalid trigger index')
        end
        for i = 1, n do add(kind, keys[i], name) end
    end
    append('input', inputs)
    append('candidate', candidates)
    assert(#registrations > start, 'empty trigger')
end

-- A Lua instruction hook cannot interrupt a C pattern match. Expose only
-- bounded, literal searches. Replace the string method table as well.
local strings = {
    byte = string.byte, char = string.char, sub = string.sub, len = string.len,
    lower = string.lower, upper = string.upper, reverse = string.reverse,
    format = function(fmt, ...)
        assert(type(fmt) == 'string' and #fmt <= 128)
        return string.format(fmt, ...)
    end,
    rep = function(s, n, sep)
        assert(type(s) == 'string' and (sep == nil or type(sep) == 'string'))
        assert(n >= 0 and n <= 65536 and (#s + #(sep or '')) * n <= 65536)
        return string.rep(s, n, sep)
    end,
    find = function(s, needle, start)
        assert(type(s) == 'string' and #s <= 4096 and type(needle) == 'string' and #needle <= 96)
        return string.find(s, needle, start, true)
    end,
}
getmetatable('').__index = strings
local env = {
    assert = assert, error = error, ipairs = ipairs, pairs = pairs, next = next,
    type = type, tonumber = tonumber, tostring = tostring, select = select,
    math = math, string = strings, utf8 = utf8, table = {
        concat = table.concat, insert = table.insert, remove = table.remove,
    },
    os = {date = function(fmt, t)
        assert(fmt == nil or (type(fmt) == 'string' and #fmt <= 128))
        return os.date(fmt, t)
    end, time = os.time, difftime = os.difftime},
    fcitx = {currentInputMethod = currentInputMethod}, ime = ime,
}
local function finish()
    sealed = true
    assert(#registrations > 0, 'missing registration')
    for _, entry in ipairs(registrations) do
        local callback = env[entry[3]]
        assert(type(callback) == 'function', 'missing callback')
        entry[5] = callback
    end
    return registrations
end
local function invoke(index, input)
    local value = registrations[index][5](input)
    if value == nil then return end
    if type(value) ~= 'table' then value = {value} end
    local out = {}
    for i = 1, 64 do
        local v = value[i]
        if v == nil then break end
        if type(v) == 'table' then
            out[i] = {text(v.suggest, 512), v.help and v.help ~= '' and text(v.help, 512) or '', true}
        else
            assert(type(v) == 'string' or type(v) == 'number', 'invalid result')
            out[i] = {text(tostring(v), 512), '', false}
        end
    end
    return out
end
return env, finish, invoke
