#!/bin/bash
set -e
if [ -f "/opt/TSL-Aegis-Desktop/chrome-sandbox" ]; then
  chown root:root "/opt/TSL-Aegis-Desktop/chrome-sandbox" || true
  chmod 4755 "/opt/TSL-Aegis-Desktop/chrome-sandbox" || true
fi
update-alternatives --install /usr/bin/tsl-aegis-desktop tsl-aegis-desktop /opt/TSL-Aegis-Desktop/tsl-aegis-desktop 100 || true
