# Road-aware delivery in DEV

Enable the spatial schema on a disposable copy of the DEV database first. Record the DEV PostgreSQL version and installed PostGIS extension version, then confirm the migration role can use or provision the extension and complete a restore. CI uses PostgreSQL 17, so rehearse on a disposable copy of the actual DEV version when it differs. The application uses its existing PostgreSQL JDBC connection. The spatial Flyway history is independent so a database without PostGIS can continue running the baseline checkout. Declared DEV deployments default to topology enabled. Set the explicit Render override `GOKUL_DELIVERY_TOPOLOGY_ENABLED=false` before deploying to a DEV database that has yet to pass these checks. Remove that override once the database is ready. Other environments remain opt-in.

| DEV setting | Purpose |
| --- | --- |
| `GOKUL_DELIVERY_TOPOLOGY_ENABLED=true` | Runs the spatial migration and gives branch managers access to the coverage map. Branches start in review-only mode. |
| `GOKUL_DELIVERY_VALHALLA_URL` | Private server-side Valhalla base URL. No browser map API key is needed for the existing OpenStreetMap map. |
| `GOKUL_DELIVERY_VALHALLA_COSTING` | Set to the field-validated `motor_scooter` or `motorcycle` profile. |
| `GOKUL_DELIVERY_VALHALLA_DATASET` | Set an explicit dataset revision and change it whenever provider tiles or routing assumptions change. |
| `GOKUL_DELIVERY_VALHALLA_PROFILE_VERIFIED=true` | Enable live route checks only after measuring local routes in both directions. |
| `GOKUL_DELIVERY_TOPOLOGY_WORKER_ENABLED` | Defaults to true. Disable temporarily to stop background generation while investigating. |

Example only: `GOKUL_DELIVERY_VALHALLA_URL=http://valhalla.internal.example.invalid:8002`.
Replace this with the actual private service URL when provisioning a new environment; never
deploy the placeholder or overwrite a working verified service. Leave
`GOKUL_DELIVERY_ROUTING_URL` empty to reuse the verified Valhalla service for dispatch. See
[grouped delivery dispatch](../grouped-delivery-dispatch.md) for the optional OSRM override.

## Prepare a branch

Open **Delivery Dispatch → Delivery setup → Coverage & schedule → Road-aware coverage**. Set the branch pin under Branches if missing. Generate a draft, inspect the linked branches and source labels, and draw any manual correction. Publish the reviewed draft. Shadow comparisons are available while the branch remains in **Review only**. Amber fallback buffers are for Admin review. They provide neither a customer ETA nor eligibility.

Keep locality and PIN configuration, eligible products, business hours and staffed windows current in the existing setup. Those controls still establish which products and rider windows the branch can promise. Publish the relevant cost policy and verify fee caps and validity dates. Set product-specific ride limits for products that need them. An unclassified product has a 15-minute limit.

Pairing is independent of checkout. The graph uses a 12 km straight-line threshold or up to 15 minutes in both measured directions. Candidate neighbor discovery is indexed within 50 km. The spatial partitions retain all branch/tier memberships and the remote checkout probe verifies up to eight nearest covering branches per request. New delivery promises recheck published coverage, the outbound route, the current cart, and existing price and capacity rules. Existing order recovery uses the persisted reservation. [The DEV routing Blueprint](../../infra/dev-valhalla/README.md) documents private hosting and the Neon migration checks. A configured router can be evaluated in shadow mode before profile verification. The worker schedules pilot renewal an hour before expiry. It keeps the approved version when verified routing reproduces the same tier coverage, including any tiers that add no area. A border edit or reset can stay in the draft while the approved version renews on its own. Each automated tier removes the faster contours at the configured geometry precision. A changed boundary remains a draft for Admin approval.

## Residential pins and polygon boundaries

New automatic drafts request high-detail (10 m generalization), polygonal 10/20/30-minute travel-time contours from the verified routing service. The displayed polygons remain the road-based estimate: no circular enlargement or hole filling is applied. Regenerate and review a new draft after deploying changes to geometry generation; automatic renewal never silently publishes a changed border.

For a pin just outside all automatic tier shells, the backend can shortlist the closest tier within 100 m of the published exterior. This is not a new delivery zone. It still requires a verified outbound route, both route endpoints within 100 m of their original locations, and the existing tier, product, pricing and capacity rules. The same shortlist applies at checkout revalidation. Interior holes, manual boundaries, disabled tiers and unverified fallback estimates cannot use this relaxation. The original customer pin is unchanged, including for rider navigation.

An endpoint gap of up to 10 m uses a small entrance allowance of one second per metre. Longer gaps, up to 100 m, require a mapped pedestrian route of at most 300 m and 300 seconds, with actual endpoints within 10 m of both requested points. A missing-edge response permits a wider 50 m candidate search, but not an expanded endpoint tolerance. In Admin → Branches, select or review the **actual rider pickup entrance** on the street map, confirm the pin and save the branch. GPS is only a way to centre the map; it does not confirm a location. Each requested GPS fix recentres the map, unless the operator has interacted with the map in the meantime. The selected entrance is the existing branch coordinate used by coverage generation, checkout and dispatch. Confirming the unchanged pin preserves all seven stored decimal places. Location changes require explicit confirmation and a matching branch revision under the branch lock; stale edits require reloading the branch. Finish outstanding delivery orders and trips before saving a different entrance. The branch write lock serializes the change with new delivery reservations. Changing it invalidates the old published coverage revision and requires review of the new coverage; existing coordinates and saved orders are not changed by deployment. A failed merchant access check is not a customer pin error. A road-pilot branch uses Valhalla for dispatch even when an alternate legacy matrix URL exists, and cannot automatically offer estimated legs if verified routing is unavailable. The delivery-readiness panel shows recent instance-local branch routing observations (last 15 minutes, scoped to the active published version); branch-specific logs omit customer coordinates. Before rollout, test actual shop entrances, residential pins, boundaries, physical barriers and excluded areas.

## Integration endpoints

| Request | Purpose |
| --- | --- |
| `POST /api/admin/branches`, existing update and activation endpoints | Existing contract. The worker observes committed changes and coalesces draft generation. |
| `GET /api/admin/branches/{id}/zones/generation` | Read draft and published version IDs, queue state and policies. |
| `POST /api/admin/branches/{id}/zones/regenerate` | Queue generation. Only the owner can pass `forceReset=true`. |
| `PUT /api/admin/branches/{id}/zones/{tier}/override` | Draft a valid Polygon or MultiPolygon with `expectedDraft` and `geometry`. |
| `POST /api/admin/branches/{id}/zones/publish` | Publish the named draft. Pass `rollback:true` and the current published ID as `expectedDraft` to restore its predecessor. |
| `PATCH /api/admin/zones/{zoneId}/status` | Set `enabled`, `fee`, and `minimum` for the zone's branch and tier. |
| `GET /api/admin/topology/map` | Authorized branch, versioned tier, partition and pair GeoJSON. |
| `POST /api/admin/branches/{id}/zones/compare` | Submit the usual checkout quote body for this branch to compare baseline windows and routed fee, minimum and timing with no writes. |
| `GET /api/zones/check` | Advisory coverage for `lat`, `lng`, and an optional stricter `maxTransitMins`. Use synthetic addresses for probes and keep query strings out of access logs. |
| `POST /api/storefront/delivery/alternatives` | Recommends the earliest feasible verified offer using server-owned product, stock, minimum and capacity checks. The customer's existing checkout reviews and binds the price independently. |

## Pilot and switchback

1. Capture baseline DEV quote latency and error rates, delivery completion, fee and time-window changes, and pickup fallback counts. Record the observation period and sample sizes. Use the shadow comparison endpoint for the same representative carts and pins at Tamkuhi Road and Tamkuhi Raj.
2. Measure actual two-wheeler rides during and outside the delivery rush, including both branch directions and nearby boundary pins. Compare estimates and handover time to observed results. Agree with the owner on acceptable checkout latency, false out-of-area rejections and late-delivery rates.
3. Set one approved branch to **Live branch pilot**. Verify the saved address, exact pin, unavailable delivery and pickup, last rider slot, stale quote reconfirmation, and payment recovery. Correlate bounded outcome counts and timing with the existing checkout metrics using branch IDs without customer pins.
4. Switch the branch to **Review only** to use baseline checkout. Review the previous published version if a border correction caused the issue. Record the switchback and rehearse database restore and provider timeout before expanding.

## Verify the Neon DEV migration role

1. In Neon, create a disposable branch from the DEV database branch. Keep the same database name and inherited roles. Find the configured DEV JDBC username in Render without revealing the password. In the Neon SQL Editor, choose the disposable branch, the same database and that exact role. Use a direct connection with the same role if the editor cannot select it.
2. Run the SQL below on the disposable branch. Check that `current_user` matches the Render JDBC username and that PostGIS reports its version.

   ```sql
   SELECT current_database(), current_user, version();
   CREATE EXTENSION IF NOT EXISTS postgis;
   SELECT postgis_full_version(), has_schema_privilege(current_user, 'public', 'CREATE');
   ```

3. To verify the complete migration, point a disposable backend at the disposable branch with the same JDBC role and enable topology. Successful startup and a successful version 1 row in `delivery_topology_schema_history` verify the migration beyond the extension check. Run this against the disposable branch before removing the explicit DEV override. No password or connection string belongs in Jira, PRs, or screenshots.
