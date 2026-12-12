#!/bin/bash
set -e
if [ -f "/opt/TSL-Aegis-Client/chrome-sandbox" ]; then
  chown root:root "/opt/TSL-Aegis-Client/chrome-sandbox" || true
  chmod 4755 "/opt/TSL-Aegis-Client/chrome-sandbox" || true
fi
update-alternatives --install /usr/bin/tsl-aegis-client tsl-aegis-client /opt/TSL-Aegis-Client/tsl-aegis-client 100 || true
