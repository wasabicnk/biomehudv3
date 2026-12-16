# Biome HUD (client-side) - Fabric 26.3

Repo layout: skin.png (your skin, 64x64), tools/gen_art.py (generates the biome pixel-art at build time),
src/main/java/com/example/biomehud/BiomeHud.java, src/main/resources/fabric.mod.json, gradle files, .github/workflows/build.yml

Build: push to GitHub -> Actions -> artifact "biomehud-jar".  Local: python tools/gen_art.py src/main/resources/assets/biomehud/textures/gui skin.png ;
copy skin.png to src/main/resources/assets/biomehud/textures/gui/skin.png ; gradle build

In game: /biomehud (settings menu), /biomehud toggle

v5: only idle animations (no movement-based animations). Standing idle = 4-phase breathing, 3-frame blink, head tilt.
After 10 s without moving, a random idle animation plays: sit (legs stretched out, foot tapping), read (page turns),
doze (nodding off, Zzz), pace (8-frame walk, turns with a front-facing frame), hum, dance, stretch (yawn),
look around (front-facing in-between frames), two-handed wave. The settings menu has a Preview button.
