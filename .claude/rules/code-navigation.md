# Code navigation in this repo

About 3,600 Kotlin files, some Java and C++. `rg -w` is the default for a
known name. Use the other tools in these cases:

- Before you change the parameters of a function or a shared constant: LSP
  `findReferences` (load it with ToolSearch `select:LSP`), and also
  `rg -w <name>`. The Kotlin server does not see `app/src/androidTest`.
- For a Media3 or other dependency type: LSP `hover`, not the library source.
- Before you read a file over about 500 lines (the player ViewModels, the
  audio sinks): `ast-grep outline <file>`, then read only the range you need.
- For the same rewrite across many files, as in an upstream sync:
  `ast-grep run -p '<pattern>' -r '<rewrite>'` prints the diff and changes
  nothing; read it, then add `-U` to apply it.
- The first LSP call after a restart runs a Gradle import (about 1 minute).
  Until it ends, `findReferences` returns only the declaration: retry, do not
  read it as "no callers".
- "Another process holds the database ... LOCK" means another Claude session
  on this checkout runs the Kotlin server. Use `rg -w`; do not stop that
  session's server.
- The server's style warnings are noise. Act on errors only. Its `R`
  diagnostics come from generated resources it does not index.
- Local builds stop the server first (`scripts/stop_kotlin_lsp.sh`); the next
  LSP call starts it again.

Setup on a new machine: `.claude/settings.json` names the plugin marketplace
and enables `kotlin-lsp`; Claude Code asks to install it when the folder is
trusted. The server itself comes from `brew install JetBrains/utils/kotlin-lsp`.
Without both, the LSP cases above fall back to `rg -w`.
