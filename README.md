# Brineland Rivals (Paper 26.4)

A Rivals-style shooting game plugin: one void world with a lobby and 8 symmetric arena maps,
1v1 / 2v2 / 3v3 matchmaking with rounds and ELO, 12 guns + knife with durability and 8 skins each,
an Armory shop (NPCs + /shop), coins, a resource pack with custom gun models, login system, NPCs,
anti-cheat and server essentials.

## Install
1. Take `Brineland.jar` from the GitHub release `latest` (or the build artifact) and put it in `plugins/`.
2. Use Paper 26.4 and Java 25. Restart. On the first start the lobby and 8 maps are built (about 1-2 minutes).
3. Players get the resource pack automatically (`config.yml` -> `resource-pack`).

## Play
`/queue` (or step on a pad in the lobby), `/shop`, `/loadout`, `/skins`, `/stats`, `/top`, `/lobby`.
Left-click shoots, right-click reloads. Guns lose durability when shot; repair them at the Armory.

## Admin
`/arena build [map]`, `/arena list`, `/arena tp <n>`, `/arena end <n>`, `/coins give|take|set <player> <n>`,
`/gun give <gun> [skin] [player]`, `/gun kit`, `/settings`, `/npc ...`.

## Updating from your phone
Upload a single file called `update.zip` to the repo root. The GitHub workflow unpacks it over the code,
builds the plugin and the resource pack and publishes both to the `latest` release.
