
# SHS WAR — OpenCode Instructions

## Project context

This is the BNP Paribas SHS WAR application module.

MemPalace is configured as an MCP server and contains indexed project knowledge in the `shs_war` wing.

## Search and analysis workflow

1. For questions about SHS functionality, architecture, code dependencies, or technical decisions, search MemPalace first using its MCP search tools.

2. Search the `shs_war` wing for relevant classes, methods, and concepts.

3. Use MemPalace results to identify potentially relevant source files.

4. Verify findings against the current source code using OpenCode's Read, Glob, or Grep tools before drawing conclusions.

5. For simple exact-name lookups, filesystem search may be used first.

6. If MemPalace returns no useful results, try a broader semantic search when appropriate, then use filesystem tools.

7. Never assume that indexed memory represents the latest source code.

## Response guidelines

- Explain which classes and methods are involved.
- Provide source file paths when available.
- Distinguish verified facts from assumptions.
- Mention when MemPalace provided useful context.
- Do not claim to have used a tool unless it was actually invoked.

## Safety

- Respect BNP Paribas security and repository policies.
- Do not expose credentials or sensitive configuration values.
- Do not automatically run broad indexing, commit, or push changes without authorization.

