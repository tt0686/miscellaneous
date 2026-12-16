
# SHS — Phase 2: MemPalace and Document Extraction

## Context

The SHS_DOCUMENTATION directory is now registered
and accessible using Claude Code's native Glob tool.

It contains 30 documents.

MemPalace is accessed exclusively through its CLI.
There is NO MemPalace MCP server.

## Objective

Determine how we can make these SHS documents
searchable through MemPalace, preserving exact
references to their original sources.

This is a READ-ONLY assessment.

## Task 1 — Review Access Permissions

Inspect the existing Read permission rules in
.claude/settings.local.json.

Report:
- Which directories they authorize.
- Whether any permissions are unnecessarily broad.
- Whether they can be narrowed to SHS_DOCUMENTATION.
- Whether the directory registration will persist
  across sessions.

Do not modify permissions or configuration.

## Task 2 — Inspect MemPalace CLI

Using read-only CLI commands:

1. Verify the installed MemPalace version.
2. Identify available document indexing commands.
3. Identify available search commands.
4. Verify supported document formats.
5. Check whether source filenames and paths are
   preserved during indexing.
6. Determine whether indexing uses external services.
7. Determine which SHS documents are already indexed.

Do not index any documents yet.

## Task 3 — Verify Extraction Capabilities

Check whether the existing environment supports:

- DOC
- DOCX
- PDF
- XLS
- XLSX
- XLSM
- PPTX

Report available libraries, missing dependencies,
and extraction limitations.

Inspect installed tools and documentation only.
Do not extract document contents yet.

## Task 4 — Design a Pilot

Propose a pilot using:

- SHS_General_Requirements.docx
- Integration Process.docx
- SHS_REQ_ShortReasonsAutomation.doc

The objective is to find documented SHS business
rules and compare them with Java code and
Sybase ASE stored procedures.

Provide:
1. Recommended extraction method.
2. Exact proposed MemPalace CLI commands.
3. Indexing architecture.
4. Source traceability strategy.
5. Search and validation tests.
6. Security considerations.

## Restrictions

Do not modify any files.
Do not install packages.
Do not change permissions.
Do not extract or index document contents.
Do not modify MemPalace.
Do not use MCP for MemPalace.
Do not upload documentation to external services.
Do not commit or push anything.

Present your findings and wait for approval.
