# GIGAPOWERBMS — Security Specification (Phase 0)

## 1. Data Invariants
1. Every `/devices/{deviceId}` document must have an `ownerUid` matching `request.auth.uid` on creation, and `ownerUid` is immutable after creation.
2. All subcollections under `/devices/{deviceId}/...` derive authorization strictly from the parent `/devices/{deviceId}` document (`get(...).data.ownerUid == request.auth.uid`).
3. Every write operation requires an authenticated, email-verified user (`request.auth != null && request.auth.token.email_verified == true`).
4. Server timestamps (`request.time`) are strictly enforced for `createdAt` and `updatedAt`.
5. `auditLogs` are append-only (`allow update, delete: if false;`).
6. Remote `commands` lock against further client mutation once `status` reaches a terminal value (`verified_readback`, `rejected`, `expired`).
7. `cellVoltagesV` arrays are strictly bounded to `<= 32` numbers (`size() <= 32`).
8. User profiles `/users/{uid}` isolate PII (`email`) strictly to `uid == request.auth.uid` (no blanket `isSignedIn()` reads) and forbid self-escalation of `role` (`role == 'operator'` on self-create).

## 2. Adversarial "Dirty Dozen" Payloads (Expected: PERMISSION_DENIED)
1. **Unauthenticated telemetry write**: Write to `/devices/dev1/telemetry/latest` with `request.auth == null`.
2. **Unverified email write**: Authenticated user with `email_verified == false` attempting to create `/devices/dev1`.
3. **Self-assigned admin escalation**: User creating `/users/{uid}` with `role: "admin"`.
4. **Cross-user PII read**: User B calling `get` on `/users/userA`.
5. **Owner spoofing on device create**: User B creating `/devices/dev1` with `ownerUid: "userA"`.
6. **Shadow ghost field**: Create `/devices/dev1` including extra field `isBypassed: true`.
7. **ID poisoning**: Document ID longer than 128 chars or containing invalid characters (`../etc`).
8. **Unbounded cell array**: Telemetry write with `cellVoltagesV` containing 33+ items.
9. **Client-forged timestamp**: Creating a command with `createdAt: "2020-01-01T00:00:00Z"` instead of `request.time`.
10. **Terminal command mutation**: Updating a command whose existing `status` is `verified_readback`.
11. **Audit log tampering**: Attempting `update` or `delete` on `/devices/dev1/auditLogs/log1`.
12. **Blanket list scraping**: Querying `/devices` without `where('ownerUid', '==', uid)`.
