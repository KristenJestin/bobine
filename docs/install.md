# Installing Bobine

No build: a release or the beta is an archive of the Releases page of this repository
(`bobine-<version>-linux-x86_64.tar.gz`, with its `.sha256`), built on Ubuntu 24.04 for Linux
x86_64. It needs glibc 2.39 or newer (Omarchy has it), and a Wayland session.

- **A release** (`vX.Y.Z`) is made when the maintainer releases a commit of `dev`.
- **A beta** (`vX.Y.Z-beta.N`, marked pre-release) is made at every merge into `dev`, once its
  tests passed. It has the version the next release will have, so it is newer than the last one.
- **An alpha** (`vX.Y.Z-alpha.<branch>.N`) is made at every push to a pull request of a `feat/…`
  or `fix/…` branch, once its tests passed, to try that pull request; they are deleted with the
  branch.

See [what a version promises](versions.md).

## Install

Bobine plays with libmpv, which the archive does not carry: install mpv's library from your
distribution first (`sudo pacman -S mpv` on Arch and Omarchy, `sudo apt install libmpv2` on
Ubuntu). Then one command installs the latest release, the latest beta, a pull request's latest
alpha, or an exact version:

```
curl -fsSL https://raw.githubusercontent.com/KristenJestin/bobine/dev/install.sh | sh
curl -fsSL https://raw.githubusercontent.com/KristenJestin/bobine/dev/install.sh | sh -s -- --channel beta
curl -fsSL https://raw.githubusercontent.com/KristenJestin/bobine/dev/install.sh | sh -s -- --channel alpha --branch feat/46-packages
curl -fsSL https://raw.githubusercontent.com/KristenJestin/bobine/dev/install.sh | sh -s -- --version 0.3.0-beta.12
```

It downloads the archive and its checksum, installs nothing when the checksum is wrong, and runs
the archive's own `install.sh`. By hand, the same in an empty folder, with `<tag>` the version
shown on the Releases page (`v0.3.0`, `v0.3.0-beta.12`):

```
gh release download <tag> -R KristenJestin/bobine --pattern 'bobine-*'
sha256sum --check bobine-*.sha256
tar -xzf bobine-*.tar.gz
cd bobine-*-linux-x86_64
./install.sh
```

It puts `bobine` in `~/.local/bin`, and the desktop entry and the icons under `~/.local/share`
(`PREFIX=/some/where` for another place), then runs `bobine --version`, which says the version,
its channel and its commit (`bobine 0.3.0-beta.12 (beta, 3f2a9c1d7b44)`). It never asks for root
and never touches `~/.config/bobine` nor the keyring. `~/.local/bin` must be in your `PATH`; the
script says so when it is not. Without `gh`, download the two files from the Releases page in a
browser and run the same commands from `sha256sum` on.

## Update

Run the same command again, or download the newer archive and run its `install.sh`: a Bobine that is playing keeps
running its old binary, and the next start runs the new one. The account and the settings in
`~/.config/bobine` stay: no new sign-in is needed within a minor version.

## Remove everything

```
rm ~/.local/bin/bobine ~/.local/share/applications/bobine.desktop
rm ~/.local/share/icons/hicolor/*/apps/bobine.*
rm -r ~/.config/bobine     # the account and the settings; the token is in the keyring (Secret Service)
```
