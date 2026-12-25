# The screens of a pull request

The `screens` workflow (`.github/workflows/screens.yml`) photographs the window on CI, so that a
change can be seen without the maintainer's machine. It runs on a pull request that touches
`src/` or `assets/`, and by hand (Actions, `screens`, Run workflow; run it on `dev` to warm the
build cache that pull requests read).

It builds `--features harness`, starts a headless sway (software rendering: pixman for the
compositor, Mesa's lavapipe and llvmpipe for the window and the player) and runs
`tools/screens.sh`: every `--screen` once in a 1440 × 810 window, a few in a 960 × 810 one, and a
short list of `--scenario`s, one after the other, each isolated from any account. The invented
films come from the harness's fake server; no network, no keyring.

## Getting them

```
gh run list --workflow screens.yml --branch <branch> --limit 1
gh run download <run-id> -n screens -D <folder>
```

The artefact (kept 14 days) holds:

- `<screen>.png`: each `--screen`, two seconds after its page showed (the harness's `PAGE shown`
  line: the page asked is current and drawn);
- `<screen>-narrow.png`: the same in the narrow window;
- `<screen>-shape.png` and `<screen>-shape-narrow.png`: the Home, a library, a film and a series
  held on the shape they show while they wait for their content (`--shapes`);
- `<scenario>-<seconds>s.png`: a scenario at set times after its page showed (or
  `<scenario>.png` when it has one capture);
- `lines.txt`: the lines the harness printed (`FRAMES`, `PAGE`, `IMAGES`…) under each run, and
  the failures;
- `logs/`: each run's whole output, and sway's.
- `a11y-*.json`: what the accessibility bus (AT-SPI) sees of the window, from
  `tools/a11y-probe.sh`: `agent-desktop` 1.4.1's answers (`status`, `list-apps`, `list-windows`,
  and `list-apps` again 5, 15 and 45 s after the Home showed), the whole tree of the `home`,
  `login`, `detail`, `playing`, `downloads`, `stats` and `stats-played` screens (`a11y-snapshot-<screen>.json`, and its
  named nodes, flat, in `a11y-names-<screen>.json`), the press of "Play" by its name on the film
  page (`a11y-click.json`, then `a11y-names-after-click.json`), the compositor's window list
  (`a11y-sway-windows.json`), the registry's children read with plain `gdbus`
  (`a11y-registry.txt`), the nodes the plain `gdbus` walk visited (`a11y-walk.txt`), and `a11y-summary.json`: the bus's state, each check (the buttons each
  screen must name, the password field without a value, no token in the tree, Play pressed by
  name reaching the player, the series page's episodes as a list, the Stats page's title, facts, lists and charts named with their figures, the search palette's field
  and results, the card's corner buttons kept in the tree and a click at a poster's corner, made
  by the harness's `card-corner` scenario with the bus on, opening the film) with what it missed, `all_found`, the windows' exit statuses and
  whether the debug build panicked. The probe runs on its own private bus after the captures and
  never fails the job; its logs are `logs/a11y-*.log`.

Open the PNGs with an image viewer (an agent's file reader shows them). The job fails when a run
shows no window, does not reach its page within 30 s, quits with an error (a screen alone that left
its page, a menu a scenario clicked that did not open: its `MENU` line), or a capture is all one
colour.

## Adding one

A new `--screen` goes in `screens` in `tools/screens.sh`; a scenario is one line of `scenarios`:
its name, the screen it runs on, when it quits, and the capture times. The comment at the top of
the script says how to place them.
