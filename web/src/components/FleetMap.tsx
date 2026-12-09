import React, { useEffect, useRef } from 'react';
import L from 'leaflet';
import type { Device, Geofence, LocationPoint } from '../types/aegis';

interface FleetMapProps {
  devices: Device[];
  geofences: Geofence[];
  trail?: LocationPoint[];
  height?: string;
  onSelectDevice?: (id: string) => void;
  onMapClick?: (lat: number, lng: number) => void;
}

export const FleetMap: React.FC<FleetMapProps> = ({
  devices,
  geofences,
  trail = [],
  height = '380px',
  onSelectDevice,
  onMapClick,
}) => {
  const containerRef = useRef<HTMLDivElement | null>(null);
  const mapRef = useRef<L.Map | null>(null);
  const layerGroupRef = useRef<L.LayerGroup | null>(null);

  useEffect(() => {
    if (!containerRef.current || mapRef.current) return;
    const map = L.map(containerRef.current, {
      center: [6.5244, 3.3792],
      zoom: 5,
      zoomControl: true,
    });
    L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png', {
      attribution: '&copy; OpenStreetMap contributors | TSL Aegis',
      maxZoom: 19,
    }).addTo(map);

    layerGroupRef.current = L.layerGroup().addTo(map);
    mapRef.current = map;

    if (onMapClick) {
      map.on('click', (e: L.LeafletMouseEvent) => onMapClick(e.latlng.lat, e.latlng.lng));
    }

    return () => {
      map.remove();
      mapRef.current = null;
      layerGroupRef.current = null;
    };
  }, []);

  useEffect(() => {
    const map = mapRef.current;
    const group = layerGroupRef.current;
    if (!map || !group) return;
    group.clearLayers();

    const bounds: L.LatLngExpression[] = [];

    // Geofence circles
    geofences.forEach((f) => {
      if (!f.active) return;
      L.circle([f.lat, f.lng], {
        radius: f.radius_m,
        color: '#0ea5e9',
        fillColor: '#38bdf8',
        fillOpacity: 0.14,
        weight: 2,
      })
        .bindTooltip(`Geofence: ${f.name} (${Math.round(f.radius_m)}m)`)
        .addTo(group);
      bounds.push([f.lat, f.lng]);
    });

    // Movement trail
    if (trail.length > 1) {
      const coords = [...trail].reverse().map((p) => [p.lat, p.lng] as L.LatLngExpression);
      L.polyline(coords, { color: '#6366f1', weight: 3, opacity: 0.85, dashArray: '6, 6' }).addTo(group);
      coords.forEach((c) => bounds.push(c));
    }

    // Device markers
    devices.forEach((d) => {
      const loc = d.latest_location;
      if (!loc) return;
      const color = d.lost_mode ? '#ef4444' : d.online ? '#10b981' : '#64748b';
      const marker = L.circleMarker([loc.lat, loc.lng], {
        radius: 9,
        fillColor: color,
        color: '#ffffff',
        weight: 2.5,
        fillOpacity: 0.95,
      }).addTo(group);

      if (loc.accuracy_m > 0) {
        L.circle([loc.lat, loc.lng], {
          radius: Math.min(loc.accuracy_m, 2000),
          color,
          fillOpacity: 0.08,
          weight: 1,
        }).addTo(group);
      }

      marker.bindPopup(
        `<div style="font-size:12px;line-height:1.4">
          <strong>${d.name}</strong><br/>
          Status: ${d.online ? 'Online' : 'Offline'}${d.lost_mode ? ' (LOST MODE)' : ''}<br/>
          Accuracy: ${Math.round(loc.accuracy_m)}m<br/>
          Updated: ${new Date(loc.recorded_at).toLocaleString()}
        </div>`
      );
      if (onSelectDevice) {
        marker.on('click', () => onSelectDevice(d.id));
      }
      bounds.push([loc.lat, loc.lng]);
    });

    if (bounds.length === 1) {
      map.setView(bounds[0], 14);
    } else if (bounds.length > 1) {
      map.fitBounds(L.latLngBounds(bounds), { padding: [36, 36], maxZoom: 15 });
    }
  }, [devices, geofences, trail, onSelectDevice]);

  return <div ref={containerRef} style={{ height, width: '100%' }} className="border border-slate-200 dark:border-slate-800 rounded-xl overflow-hidden" />;
};
