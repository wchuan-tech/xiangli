#!/bin/sh
set -eu

CONFIG=/tmp/alertmanager.yml
if [ -n "${ALERTMANAGER_WEBHOOK_URL:-}" ]; then
  cat > "$CONFIG" <<EOF
route:
  receiver: webhook
  group_by: [alertname, severity]
  group_wait: 30s
  group_interval: 5m
  repeat_interval: 4h
receivers:
  - name: webhook
    webhook_configs:
      - url: "${ALERTMANAGER_WEBHOOK_URL}"
        send_resolved: true
EOF
else
  cp /etc/alertmanager/alertmanager.yml "$CONFIG"
fi

exec /bin/alertmanager --config.file="$CONFIG" --storage.path=/alertmanager
