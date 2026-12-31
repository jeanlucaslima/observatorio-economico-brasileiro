# Rules for agents working in this repository

## Stay inside the repository

Never create, modify, move or delete anything outside this repository's directory. This holds for
every agent and subagent, for every tool (file writes, shell commands, scripts you run, installers),
and for unattended or overnight sessions just as much as interactive ones.

In particular, never:

- create files or directories in `~` or anywhere else on the machine (no `~/observatorio`, no
  `~/.config/...`, no `~/.pgpass`, no `/tmp` or `/usr/local` paths);
- install or load anything that persists on the machine: launchd agents, cron jobs, shell profile
  edits, global packages, toolchains, global git config;
- create or alter databases, roles or other state of services running on the machine;
- run a repository script (`ops/*.sh` and the like) whose defaults write outside the repository.
  Check where it writes first, and point it inside the repository.

Runtime state that must exist on disk (artifacts, logs, installed builds, backups, research notes,
progress logs, downloads) goes under `data/` at the repository root, which is gitignored. Set
`OBSERVATORIO_HOME`, `OBSERVATORIO_ROOT`, `OBSERVATORIO_CONFIG` and similar to paths under it.

The only exceptions are the two locations the Claude Code harness itself provides: the session
scratchpad directory for throwaway files, and Claude's own memory directory.

If a task cannot be done without touching something outside the repository, stop and ask the owner,
naming the exact path or system change. A general instruction to "set it up" or "keep going" is not
permission. Permission given for one path or one change does not extend to another.

Reading outside the repository (toolchains, documentation, system information) is fine.
