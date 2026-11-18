Before implementing the connector, inspect the existing local SHS project and determine how Claude Code is configured there to use MemPalace through the MemPalace CLI.

Reuse the same MemPalace CLI integration approach in this repository.

Do not configure MCP for MemPalace; the existing SHS setup uses the CLI.

Add the appropriate instructions to this repository's `CLAUDE.md` so that future Claude Code sessions know:

- MemPalace is available through the CLI.
- It should be consulted when historical SHS, Sybase ASE, architecture, or previous implementation decisions are relevant.
- Project-specific source code and current repository contents remain authoritative when they conflict with older remembered information.
- Do not duplicate or recreate the MemPalace database.
- Do not modify the existing global MemPalace installation unless necessary.

First show me what MemPalace configuration/instructions you found in the SHS project and what you propose to reuse before changing anything.
