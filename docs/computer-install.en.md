# Install the desktop CLI

[简体中文](computer-install.md) | English

Run these commands from a verified checkout of the repository. The [project manifest](../companions/deck/pyproject.toml) defines the Python requirement and entry point.

```sh
pipx install ./companions/deck
deck --help
```

To change versions, run `pipx install --force ./companions/deck` from the corresponding checkout. Remove the package with `pipx uninstall deck-phone-cli`. For a one-off invocation use `python3 companions/deck/scripts/deck_cli.py --help`.

Connecting an authorized device also requires Android platform tools. Read the [scope of the remote task service](computer.en.md) before [using the CLI](cli.en.md).
