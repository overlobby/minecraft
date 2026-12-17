# A screen without a screen, and graphics in software: enough for the real game.
FROM debian:13-slim
RUN apt-get update && apt-get install -y --no-install-recommends \
        python3 procps ca-certificates xvfb xdotool imagemagick x11-utils \
        libgl1 libgl1-mesa-dri libegl1 libgles2 mesa-vulkan-drivers libvulkan1 \
        libx11-6 libxext6 libxcursor1 libxi6 libxrandr2 libxxf86vm1 libxss1 libxkbcommon0 \
        libwayland-client0 libasound2t64 libpulse0 libopenal1 fontconfig \
    && rm -rf /var/lib/apt/lists/*
