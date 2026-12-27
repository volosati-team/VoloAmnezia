foreach(dll IN LISTS DLLS)
    if(dll)
        execute_process(
            COMMAND "${CMAKE_COMMAND}" -E copy_if_different "${dll}" "${DESTINATION}"
            COMMAND_ERROR_IS_FATAL ANY
        )
    endif()
endforeach()
