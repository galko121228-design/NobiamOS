# How the Ping and FPS overlays measure

## Ping (`net_stats`)

The HUD shows a smoothed **RakNet datagram RTT**: elapsed monotonic time from an observed successful send to a matching acknowledgment. A sample stays valid only for the current live session and expires without fresh observations. The output is an estimate of transport RTT (including ACK scheduling), not ICMP, server tick time, or necessarily the exact figure the Bedrock menu reports. No packets are generated. If the monitor cannot recognize a live server or sample its traffic, it shows `--`. A period of socket silence is not proof of disconnection.

`netstats.cpp` passively observes the supported `sendto`, `recvfrom`, `sendmsg` and `recvmsg` paths. The tracker separates the socket and endpoint, validates complete RakNet ACKs including the optional arrival-rate field, excludes ambiguous repeated sequence numbers, and forgets the old measurement on reconnect. It uses a try-lock on the networking path and skips observations it cannot safely inspect. Other transports and layouts are not inferred from arbitrary traffic. `LeviNet` logs supported hooks.

## FPS (`fps_display`)

Counts successful plain, KHR, and EXT EGL swaps for an EGL surface linked to Minecraft's Android window, without counting nested calls twice. Measures intervals over at least one second and rounds to the nearest frame per second. It does not use a same-size offscreen surface as evidence. Unknown surface, stalled submissions, unsupported drivers/call paths, and Vulkan without EGL swaps yield `--`. This is frame **submission** rate, not Android compositor presentation rate or the display refresh rate.

## FPS Unlock (`fps_unlock`)

Separate from monitoring. Enable explicitly in the mod menu; restart Minecraft to apply or restore the Bedrock options. See `PERFORMANCE_AND_FPS_RU.md` for supported paths, restoration behavior, and limitations.

## Host checks

From the `app/src/main/cpp/inbuiltmods` directory:

```sh
g++ -std=c++20 -Isrc tests/netstats_core_test.cpp -o /tmp/netstats && /tmp/netstats
g++ -std=c++20 -Isrc tests/fps_meter_test.cpp -o /tmp/fps-meter && /tmp/fps-meter
```

Real Android EGL paths, network captures and touch behavior still require device verification.
