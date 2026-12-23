**Risk of Rain 2 (Unity 2019.4 on Mono, a Windows game converted to a macOS ARM64 build) now runs with all controls. Three fixes, patch attached**

Machlator 0.4.75, Adreno 830. The game boots, loads, reaches the menus at about 40 fps, and the touchscreen gamepad works: all buttons, both sticks, both triggers and the D-pad.

## 1. Crash at about 59% while loading: `precise::` in the MSL parser

The log ended in a SIGSEGV (null pointer) in `UnityPlayer.dylib` after about 1,460 `MSL: ... N errors` counter increments. Nearly all errors were `call of an expression that is not a function name` on `precise::max(...)`, `precise::min(...)` and `precise::clamp(...)`. `msl_parser.cpp` stripped a `metal::` prefix from calls but not `precise::` or `fast::`, so the call became one scoped name. The shader's pipeline was never made and Unity dereferenced it later. The fix (`msl_parser.cpp`, 7 lines) drops a `precise::` or `fast::` qualifier like `metal::`. After it the game gets past loading.

Some other shaders in the same log still fail (`render_target_array_index`, an unknown `__attribute__`, "only type and integer template parameters"). They are not touched here.

## 2. No controller at all: the pad is hidden once something asks GameController for its profile

The game ships a small plugin (`libRoR2MacDpad.dylib`) that calls `-[GCController extendedGamepad]`. Machlator then logs `Virtual pad not shown as a HID device: the game reads it through GameController` at the first press and never shows the HID pad, but nothing in the game reads the GameController values (the log says `read by the game 0 times`). With the first press before the plugin loads, the pad did attach as HID. So for Mono Unity games the HID pad is now offered from Unity's first look (`UnityPlayer.dylib` counts as the game for `set_hid_game_hooks`), like a controller plugged in before the start.

## 3. Wrong buttons and axes: the game's Rewired uses a Windows XInput layout

Rewired recognised the pad (`Xbox 360 Controller`, 14 buttons, 6 axes: A, B, X, Y, Left Shoulder, Right Shoulder, Back, Start, Left Stick Button, Right Stick Button, D-Pad Up/Right/Down/Left; Left Stick X/Y, Right Stick X/Y, Left/Right Trigger, no hats) but numbered the elements as on Windows. With the 360Controller driver's order (d-pad first, A B X Y last) the d-pad pressed A, the face buttons did nothing, the left stick drove the right stick and the triggers. For such a game the HID pad is now listed in the XInput order: buttons A B X Y LB RB Back Start LS RS then d-pad up right down left; axes left stick X Y, both triggers as one axis (right trigger positive), right stick X Y, and the d-pad as two more axes (X right positive, Y up positive), which is where Rewired takes its D-Pad buttons from in this definition. `set_hid_xinput_button_order()` switches this; the report layout is unchanged, only the order of the elements.

## Limits

- The XInput order is switched on for every game that has both `UnityPlayer.dylib` and `libmonobdwgc-2.0.dylib`. A Mono game that ships Rewired's native macOS plugin probably needs the old order, and I could not tell the two apart from the image hook. A setting per game would be the way if you want to keep both.
- The Java hat switch (37a1780) is not touched: the XInput order has no hat, its d-pad is the two axes.
- Tested on one game and one phone.

The patch (`machlator_RoR2_fixes_for_upstream.patch`) is against `main` at 78abbe5 and touches `msl_parser.cpp`, `iokit_hid.cpp`, `frameworks_core.hpp` and `engines/unity/rewired_pad.cpp`. I worked this out with Claude's help, reading the logs and Machlator's source.
