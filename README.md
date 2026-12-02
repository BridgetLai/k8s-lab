# k8s-lab

A hands-on Kubernetes lab: a small Spring Boot service deployed to a three-node
[kind](https://kind.sigs.k8s.io/) cluster. The point is not the application — it is
observing how Kubernetes actually behaves during rollouts, probe failures, bad config,
and resource pressure.

The service exposes a JSON endpoint, health probes, and a deliberately slow startup so
each failure mode can be reproduced on purpose.

## What it demonstrates

| Topic | Where |
|---|---|
| Zero-downtime rolling update (`maxUnavailable: 0`, `maxSurge: 1`) | `k8s/10-deployment.yaml` |
| Startup probe gate for a slow JVM boot | `SlowStart.java`, `startupProbe` |
| Separate liveness / readiness semantics | `application.properties`, probe paths |
| ConfigMap and Secret injection via `envFrom` / `secretKeyRef` | `k8s/10-deployment.yaml` |
| `ResourceQuota`-driven eviction and blocked rollouts | `k8s/92-quota.yaml` |
| Graceful shutdown (`preStop` + `server.shutdown=graceful`) | Deployment lifecycle + properties |
| Container-aware JVM sizing (`-XX:MaxRAMPercentage`) | `Dockerfile` |
| Multi-stage, non-root, cached image build | `Dockerfile` |

## Layout

```
.
├── src/main/java/dev/bridget/k8s_lab/
│   ├── K8sLabApplication.java   # Spring Boot entry point
│   ├── DemoController.java      # GET /api/hello
│   └── SlowStart.java           # optional startup delay (DEMO_STARTUP_DELAY_MS)
├── src/main/resources/application.properties
├── k8s/
│   ├── 00-namespace.yaml        # namespace: k8s-lab
│   ├── 10-deployment.yaml       # 2 replicas, probes, resources, env injection
│   ├── 20-service.yaml          # NodePort 30080 -> 8080
│   └── 92-quota.yaml            # ResourceQuota: max 2 pods
├── kind-config.yaml             # control-plane + 2 workers, host port 30080
├── evidence/                    # captured kubectl output from a real run
├── Dockerfile
└── pom.xml
```

## Prerequisites

- Docker
- [kind](https://kind.sigs.k8s.io/docs/user/quick-start/#installation)
- `kubectl`
- JDK 17 and Maven (the wrapper `./mvnw` is included)

## Run it

```bash
# 1. Create the 3-node cluster
kind create cluster --name k8s-lab --config kind-config.yaml

# 2. Build the image and load it into the cluster
docker build -t k8s-lab:1.0 .
kind load docker-image k8s-lab:1.0 --name k8s-lab

# 3. Create the namespace
kubectl apply -f k8s/00-namespace.yaml

# 4. Create the ConfigMap and Secret referenced by the Deployment.
#    These are intentionally not committed to the repo.
kubectl -n k8s-lab create configmap k8s-lab-config \
  --from-literal=DEMO_GREETING="hello from ConfigMap"
kubectl -n k8s-lab create secret generic k8s-lab-secret \
  --from-literal=DEMO_PASSWORD="change-me"

# 5. Deploy
kubectl apply -f k8s/92-quota.yaml
kubectl apply -f k8s/20-service.yaml
kubectl apply -f k8s/10-deployment.yaml

# 6. Wait for the rollout (startup delay is 20s, so this takes a moment)
kubectl -n k8s-lab rollout status deployment/k8s-lab
```

The kind config maps NodePort `30080` to the host, so the service is reachable at:

```bash
curl http://localhost:30080/api/hello
```

```json
{
  "greeting": "hello from ConfigMap",
  "hostname": "k8s-lab-5f679d8fdb-kdgrf",
  "maxHeapMb": "384"
}
```

## The application

| Endpoint / setting | Behaviour |
|---|---|
| `GET /api/hello` | Returns the greeting, pod hostname, and the JVM max heap in MiB. |
| `GET /actuator/health/liveness` | Liveness probe target. |
| `GET /actuator/health/readiness` | Readiness probe target. |
| `DEMO_STARTUP_DELAY_MS` | Sleeps before the context finishes starting (set to `20000` in the Deployment). |
| `DEMO_GREETING` | Bound to `demo.greeting`; supplied by the ConfigMap. |
| `DEMO_PASSWORD` | Takes precedence over any password in the ConfigMap; supplied by the Secret. |

Probe tuning in the Deployment:

- **startupProbe** — `/actuator/health/liveness`, every 2s, 30 failures allowed → up to 60s for boot.
- **livenessProbe** — every 5s, 3 failures → restart.
- **readinessProbe** — every 5s after a 5s delay, 2 failures → removed from Service endpoints.

The `startupProbe` budget covers the 20s `SlowStart` delay. Without it, a liveness probe
would kill the container before Spring Boot ever finished starting.

## Exercises

Each exercise is meant to be run and observed, not just read.

1. **Zero-downtime rollout.** Edit an env var or the image tag, then watch
   `kubectl -n k8s-lab rollout status deployment/k8s-lab -w`. With
   `maxUnavailable: 0`, old pods stay Ready until new ones pass readiness.
2. **Probe failure modes.** Point a probe at a non-existent path (or disable
   `management.endpoint.health.probes.enabled`) and watch the events show `404` /
   `connection refused` before the pod is restarted or removed from endpoints.
3. **Missing ConfigMap or Secret.** Delete `k8s-lab-config` or `k8s-lab-secret` and
   restart the Deployment. Pods stall in `CreateContainerConfigError` (Secret) or fail
   to mount (`configmap "..." not found`), exactly as captured in `evidence/events.txt`.
4. **ResourceQuota.** `kubectl -n k8s-lab scale deployment/k8s-lab --replicas=3` is
   rejected because the quota allows only 2 pods. The same quota blocks a rolling update
   that would need a third surge pod — a common reason a rollout gets stuck.
5. **JVM sizing.** Compare `maxHeapMb` in `/api/hello` with the container memory limit
   (`512Mi` × `MaxRAMPercentage 75%` ≈ 384 MiB).
6. **Graceful termination.** Hit the endpoint in a loop while deleting a pod; the
   `preStop` sleep plus graceful shutdown drains in-flight requests.

Useful commands:

```bash
kubectl -n k8s-lab get pods -o wide
kubectl -n k8s-lab describe deployment k8s-lab
kubectl -n k8s-lab get events --sort-by=.lastTimestamp
kubectl -n k8s-lab rollout history deployment/k8s-lab
```

## Evidence

`evidence/` contains output captured from an actual run on kind v1.37.0:

- `summary.txt` — node inventory, deployment state, rollout history, image size (284.7 MB).
- `events.txt` — rollout and probe events, including a missing ConfigMap, readiness
  `503`s, and `connection refused` during startup.
- `describe-pod.txt` — probe configuration, resource requests/limits, and injected
  environment from the ConfigMap and Secret.

## Known gaps

- The `k8s-lab-config` ConfigMap and `k8s-lab-secret` Secret are not committed; create
  them as shown above.
- `pom.xml` sets `maven.compiler.source/target` to `8` while the project targets Java 17
  (and Spring Boot 4 requires 17+). This should be aligned to `17`.
- The image is built for local kind use only; there is no registry push or CI workflow.

## Teardown

```bash
kind delete cluster --name k8s-lab
```
