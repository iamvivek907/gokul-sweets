# Gokul Sweets DEV routing

The Blueprint at `infra/dev-valhalla/render.yaml` defines one private Valhalla service in the same Render workspace and Singapore region as `gokul-sweets-backend-dev`. Import only this Blueprint file after provisioning is approved. It does not manage the existing backend, its environment, or its database.

The Docker build clips a single public Geofabrik India snapshot to eastern Uttar Pradesh and adjacent Bihar. The graph stays inside the image, so the running service does not download map data or build tiles at startup. The pilot extract uses left-hand traffic via Valhalla's default admin processing with an empty admin database path. It serves duration and isochrone requests for the pilot and has no real-time traffic feed. OpenStreetMap data © OpenStreetMap contributors, available under the [ODbL](https://www.openstreetmap.org/copyright).

## Local verification

Run these commands on a machine with Docker, curl, and jq. A cold build downloads the India extract, which is roughly 1.6 GB. Use `--no-cache` for an intentional snapshot refresh. Pass `--build-arg MAP_SOURCE=<dated Geofabrik India file URL>` when a specific retained source snapshot is needed.

```sh
docker build -t gokul-valhalla-dev infra/dev-valhalla
docker run --rm --name gokul-valhalla-dev --memory=512m --cpus=0.5 \
  -p 127.0.0.1:8002:8002 gokul-valhalla-dev
```

In a second terminal, run `infra/dev-valhalla/smoke.sh http://127.0.0.1:8002`. It checks both route directions and the three isochrone polygons using synthetic points. Confirm the service stays within the memory limit under the branch's expected test load before choosing a Render plan.

## Wire the DEV backend after verification

1. Read the private **Connect → Internal** address from the created Valhalla service. Confirm the DEV backend and Valhalla can reach each other on Render's private network. Run the same route and isochrone smoke checks inside that network. Capture the render image's source commit and the clipped dataset digest printed at router startup.
2. Identify the exact Neon DEV database and application role. Confirm PostGIS is installed or can be installed by the migration role, and verify on a disposable database branch or restore. The topology migration needs access to the same DEV schema as the existing delivery tables.
3. Stage `GOKUL_DELIVERY_TOPOLOGY_ENABLED=true`, `GOKUL_DELIVERY_VALHALLA_URL=http://<actual-private-host>:8002`, `GOKUL_DELIVERY_VALHALLA_COSTING=motor_scooter`, and `GOKUL_DELIVERY_VALHALLA_DATASET=<image-source-commit>:<dataset-sha256>` on `gokul-sweets-backend-dev`. Save the variables for the next DEV deployment.
4. Once GET-48 is deployed, generate and inspect the draft in Admin. Keep `GOKUL_DELIVERY_VALHALLA_PROFILE_VERIFIED=false` while checking Valhalla results against real rides. Enable the worker with `GOKUL_DELIVERY_TOPOLOGY_WORKER_ENABLED=true`. Use the pilot only after field validation and approval.
