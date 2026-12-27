# Java cannot start in a folder that was deleted. `dawr exec` hears about it, because its command must not run somewhere else.
# In some shells `pwd` still answers there, so this compares the folder itself. A new zsh does not know its path and says `.`.
unset DAWR_FOLDER_GONE
case $PWD in
    /*) [ . -ef "$PWD" ] ;;
    *) false ;;
esac 2>/dev/null || /bin/pwd -P >/dev/null 2>&1 || {
    cd / && export DAWR_FOLDER_GONE=1
}
