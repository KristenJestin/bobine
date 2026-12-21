# What a version promises

Nobody edits a version: it is computed from the Angular subjects of the pull requests merged into
`dev` since the last release (`feat` moves the minor in `0.x`, `fix` the patch, a breaking change
also the minor), and the binary reports it with `bobine --version` and in Settings › About. A
local build says `0.0.0-dev`. How it is computed, published and released: [releases](releases.md).

Bobine is in `0.x`: a 1.0 is the maintainer's decision, made with a `Release-As: 1.0.0` footer.
From 1.0, a breaking change (a `!` after the type, or a `BREAKING CHANGE:` footer) makes a new
major version, and a `feat` moves the minor. The promises below hold **within a minor version**
(`0.3.x`). A beta (`vX.Y.Z-beta.N`) or an alpha (`vX.Y.Z-alpha.<branch>.N`) is the version the
next release will have and promises nothing beyond what the last release did, until it is
released.

A change is breaking when it breaks one of two promises.

## The command line

`bobine` and its flags.

Breaking: a flag removed or renamed, or one that no longer does what it did.
Not breaking: a new optional flag.

## What Bobine keeps

The account file (`account.toml`) and the settings (`settings.toml`) in `~/.config/bobine`
(or `$XDG_CONFIG_HOME/bobine`), and the access token in the keyring. An update keeps them and
reads them: no new sign-in within a minor.

Breaking: a change that makes the viewer sign in again or edit a file by hand.
Not breaking: a file that Bobine migrates by itself and keeps the meaning of.
