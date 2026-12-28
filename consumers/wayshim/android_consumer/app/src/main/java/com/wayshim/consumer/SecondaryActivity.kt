package com.wayshim.consumer

/**
 * A secondary window. Behaviour is identical to [MainActivity] -- it inherits
 * everything -- but it is declared separately in the manifest with
 * `documentLaunchMode="always"` so each launch spins up a new task/window in
 * the same process. Launch it with [MainActivity.EXTRA_SOCKET_PATH] /
 * [MainActivity.EXTRA_WINDOW_NAME] extras to point it at another daemon and title its window.
 */
class SecondaryActivity : MainActivity()
