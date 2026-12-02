# Supplement upstream translations for the OpenCC profiles shipped with Android.
find_program(GETTEXT_MSGCAT_EXECUTABLE msgcat REQUIRED)

set(domain fcitx5-chinese-addons)
set(mo_files)
# The upstream and merged catalogs can have the same modification time.
# Always install the merged copy over upstream's catalog.
install(CODE [[
    set(_previous_install_always "$ENV{CMAKE_INSTALL_ALWAYS}")
    set(ENV{CMAKE_INSTALL_ALWAYS} 1)
]] COMPONENT translation)
foreach(language zh_CN zh_TW)
    set(overlay "${CMAKE_CURRENT_SOURCE_DIR}/${language}.po")
    set(upstream "${CMAKE_CURRENT_SOURCE_DIR}/../fcitx5-chinese-addons/po/${language}.po")
    set(merged "${CMAKE_CURRENT_BINARY_DIR}/${language}.po")
    set(mo "${CMAKE_CURRENT_BINARY_DIR}/${domain}-${language}.mo")
    add_custom_command(
        OUTPUT "${mo}"
        COMMAND "${GETTEXT_MSGCAT_EXECUTABLE}" --use-first -o "${merged}" "${overlay}" "${upstream}"
        COMMAND "${GETTEXT_MSGFMT_EXECUTABLE}" --check -o "${mo}" "${merged}"
        DEPENDS "${overlay}" "${upstream}"
        BYPRODUCTS "${merged}"
        VERBATIM
    )
    list(APPEND mo_files "${mo}")
    # Installed after upstream's catalog, retaining all unrelated translations.
    install(FILES "${mo}" RENAME "${domain}.mo"
        DESTINATION "${FCITX_INSTALL_LOCALEDIR}/${language}/LC_MESSAGES"
        COMPONENT translation)
endforeach()
install(CODE [[
    set(ENV{CMAKE_INSTALL_ALWAYS} "${_previous_install_always}")
    unset(_previous_install_always)
]] COMPONENT translation)
add_custom_target(chinese-addons-translation-overlay DEPENDS ${mo_files})
add_dependencies(translation-file chinese-addons-translation-overlay)
