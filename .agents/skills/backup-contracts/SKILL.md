---
name: backup-contracts
description: Design or change pairing, upload-status, receipt or commit JSON contracts across the Kotlin app and TypeScript connector. Use for changes to OpenAPI, Zod or Kotlin wire models.
---

# Backup Contracts

1. Find the OpenAPI 3.1 operation and its application-state transition. Record the owner, credential, destination scope, replay behavior, success body and actionable failure codes. Keep tus binary transport and headers separately specified.
2. Edit the OpenAPI definition and shared JSON fixtures together. Use the same wire names and required/optional/null semantics in both clients. Define numeric limits precisely. A Kotlin Long may exceed the exact integer range of a JavaScript Number; choose and document an interoperable bound or encoding before expanding it.
3. Validate untrusted JSON at the connector boundary with Zod. Decode it into typed Kotlin models and check domain constraints on Android. Verify authorization and current file state after parsing.
4. Run the same valid and invalid fixture corpus in Vitest and Android unit tests. Include a 4 GiB length, wrong type, missing required field, invalid digest, and conflicting result fields. Test scope violations and conflicting replays at the handler level.
4a. Rev 1.2 verification: the PC returns one whole-file sha256 and actual byte_length bound to the sealed_version (GET /uploads/{id}/digest, If-Match). Test stale seal (412), wrong length and polls that must reuse the same result. Chunk digest lists are out of core.
5. For a committed receipt require the expected operation, owner, destination, source digest and byte count. Report schema changes, compatibility impact and any disagreement between validators.

Example request: “Specify the response when the phone replays a commit whose first response was lost.”
