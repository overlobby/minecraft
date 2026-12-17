# CLAUDE.md

For AI coding tools. The guidance is the same as for people: read [CONTRIBUTING.md](CONTRIBUTING.md)
(layout, commands, rules) before changing anything, and [PROTOCOL.md](PROTOCOL.md) before touching
what goes over the network.

- This repository is public, and depends on nothing outside it.
- For ordinary changes run `./gradlew :core:test :shared:test`, and build the versions you touched
  (`./gradlew :mod:26.4:build`). Stop the daemons afterwards: `./gradlew --stop`.
- `smoke/run.sh` starts real games in Docker and takes minutes for each. Run it only when asked.
