# cli
The Latte CLI which includes the main runtime, build tool, dependency management, etc.

## Building and testing

The project builds with Latte: `latte build`, `latte test`, `latte release`. The tests need FusionAuth and MinIO running in Docker and two properties in `~/.config/latte/config.properties`. See [Test prerequisites](CLAUDE.md#test-prerequisites) in `CLAUDE.md` for the setup.
