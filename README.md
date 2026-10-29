
@AGENTS.md

# Claude Code — MemPalace Integration

## Memory retrieval
Use the approved MemPalace CLI instead of MCP.

For SHS architecture, business rules, incidents,
and previous technical decisions, search memory first:

mempalace search "<query>" --wing shs_war --results 5

Verify retrieved information against current source code.

## Persistent memory
Preserve significant technical decisions, investigation
findings, implementation explanations, and corrections
using the configured MemPalace hooks.

Do not claim information was saved unless confirmed.

## Efficiency
- Use MemPalace for semantic or historical searches.
- Use Grep/Glob for simple exact-name searches.
- Retrieve focused results rather than entire files.
- Avoid unnecessary memory searches.

## Security
- Restrict memory operations to approved SHS content.
- Do not save credentials, tokens, or passwords.
- Never use MCP as a workaround for policy restrictions.
