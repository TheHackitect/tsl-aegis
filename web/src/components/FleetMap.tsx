import React, { useEffect, useMemo, useRef, useState } from 'react';
import L from 'leaflet';
import { Compass, Crosshair, Layers, LocateFixed, Navigation } from 'lucide-react';
import type { Device, Geofence, LocationPoint } from '../types/aegis';
import { formatLastSeen } from '../utils/time';

type MapStyleKey = 'google_hybrid' | 'google_sat' | 'google_roads' | 'osm' | 'dark';

const MAP_LAYERS: Record<MapStyleKey, { label: string; url: string; attribution: string; maxZoom: number }> = {
  google_hybrid: {
    label: 'Google Hybrid',
    url: 'https://mt1.google.com/vt/lyrs=y&x={x}&y={y}&z={z}',
    attribution: '&copy; Google Maps | TSL Aegis',
    maxZoom: 21,
  },
  google_sat: {
    label: 'Google Satellite',
    url: 'https://mt1.google.com/vt/lyrs=s&x={x}&y={y}&z={z}',
    attribution: '&copy; Google Satellite | TSL Aegis',
    maxZoom: 21,
  },
  google_roads: {
    label: 'Google Roads',
    url: 'https://mt1.google.com/vt/lyrs=m&x={x}&y={y}&z={z}',
    attribution: '&copy; Google Maps | TSL Aegis',
    maxZoom: 21,
  },
  osm: {
    label: 'OpenStreetMap',
    url: 'https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png',
    attribution: '&copy; OpenStreetMap contributors | TSL Aegis',
    maxZoom: 19,
  },
  dark: {
    label: 'Tactical Dark',
    url: 'https://{s}.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}{r}.png',
    attribution: '&copy; CARTO &copy; OSM | TSL Aegis',
    maxZoom: 20,
  },
};

function haversineMeters(lat1: number, lng1: number, lat2: number, lng2: number): number {
  const R = 6371000;
  const toRad = (deg: number) => (deg * Math.PI) / 180;
  const dLat = toRad(lat2 - lat1);
  const dLng = toRad(lng2 - lng1);
  const a =
    Math.sin(dLat / 2) ** 2 +
    Math.cos(toRad(lat1)) * Math.cos(toRad(lat2)) * Math.sin(dLng / 2) ** 2;
  return R * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
}

function computeBearingDeg(lat1: number, lng1: number, lat2: number, lng2: number): number {
  const toRad = (deg: number) => (deg * Math.PI) / 180;
  const toDeg = (rad: number) => (rad * 180) / Math.PI;
  const y = Math.sin(toRad(lng2 - lng1)) * Math.cos(toRad(lat2));
  const x =
    Math.cos(toRad(lat1)) * Math.sin(toRad(lat2)) -
    Math.sin(toRad(lat1)) * Math.cos(toRad(lat2)) * Math.cos(toRad(lng2 - lng1));
  return (toDeg(Math.atan2(y, x)) + 360) % 360;
}

function compassLabel(deg: number): string {
  const dirs = ['N', 'NE', 'E', 'SE', 'S', 'SW', 'W', 'NW'];
  return dirs[Math.round(deg / 45) % 8];
}

function formatDistance(meters: number): string {
  if (meters < 1000) return `${Math.round(meters)} m`;
  return `${(meters / 1000).toFixed(2)} km`;
}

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
  height = '420px',
  onSelectDevice,
  onMapClick,
}) => {
  const containerRef = useRef<HTMLDivElement | null>(null);
  const mapRef = useRef<L.Map | null>(null);
  const tileLayerRef = useRef<L.TileLayer | null>(null);
  const layerGroupRef = useRef<L.LayerGroup | null>(null);
  const hasFittedInitialRef = useRef(false);

  const [mapStyle, setMapStyle] = useState<MapStyleKey>(() => {
    const saved = localStorage.getItem('tsl_aegis_map_style') as MapStyleKey | null;
    return saved && MAP_LAYERS[saved] ? saved : 'google_hybrid';
  });
  const [followTarget, setFollowTarget] = useState(false);
  const [trackingAdmin, setTrackingAdmin] = useState(false);
  const [adminPos, setAdminPos] = useState<{ lat: number; lng: number; accuracy: number } | null>(null);
  const [geoError, setGeoError] = useState('');
  const watchIdRef = useRef<number | null>(null);

  const onSelectRef = useRef(onSelectDevice);
  onSelectRef.current = onSelectDevice;
  const onMapClickRef = useRef(onMapClick);
  onMapClickRef.current = onMapClick;

  // Initialize Leaflet map once
  useEffect(() => {
    if (!containerRef.current || mapRef.current) return;
    const map = L.map(containerRef.current, {
      center: [6.5244, 3.3792],
      zoom: 5,
      zoomControl: true,
      maxZoom: 21,
    });

    const cfg = MAP_LAYERS[mapStyle];
    tileLayerRef.current = L.tileLayer(cfg.url, {
      attribution: cfg.attribution,
      maxZoom: cfg.maxZoom,
    }).addTo(map);

    layerGroupRef.current = L.layerGroup().addTo(map);
    mapRef.current = map;

    map.on('click', (e: L.LeafletMouseEvent) => {
      onMapClickRef.current?.(e.latlng.lat, e.latlng.lng);
    });

    // If user manually drags or zooms, automatically disable auto-follow so we never fight the user
    map.on('dragstart', () => setFollowTarget(false));

    return () => {
      map.remove();
      mapRef.current = null;
      tileLayerRef.current = null;
      layerGroupRef.current = null;
      hasFittedInitialRef.current = false;
    };
  }, []);

  // Switch tile layer cleanly WITHOUT resetting zoom or center
  useEffect(() => {
    const map = mapRef.current;
    if (!map) return;
    localStorage.setItem('tsl_aegis_map_style', mapStyle);
    if (tileLayerRef.current) {
      map.removeLayer(tileLayerRef.current);
    }
    const cfg = MAP_LAYERS[mapStyle];
    tileLayerRef.current = L.tileLayer(cfg.url, {
      attribution: cfg.attribution,
      maxZoom: cfg.maxZoom,
    }).addTo(map);
  }, [mapStyle]);

  // Admin / Controller real-time geolocation watcher for proximity tracking
  useEffect(() => {
    if (!trackingAdmin) {
      if (watchIdRef.current !== null && navigator.geolocation) {
        navigator.geolocation.clearWatch(watchIdRef.current);
        watchIdRef.current = null;
      }
      setAdminPos(null);
      setGeoError('');
      return;
    }
    if (!navigator.geolocation) {
      setGeoError('Geolocation is not supported in this browser.');
      setTrackingAdmin(false);
      return;
    }
    setGeoError('');
    watchIdRef.current = navigator.geolocation.watchPosition(
      (pos) => {
        setAdminPos({
          lat: pos.coords.latitude,
          lng: pos.coords.longitude,
          accuracy: pos.coords.accuracy,
        });
      },
      (err) => {
        setGeoError(err.message || 'Location permission denied on admin device.');
      },
      { enableHighAccuracy: true, maximumAge: 3000, timeout: 15000 }
    );
    return () => {
      if (watchIdRef.current !== null && navigator.geolocation) {
        navigator.geolocation.clearWatch(watchIdRef.current);
        watchIdRef.current = null;
      }
    };
  }, [trackingAdmin]);

  // Compute primary tracked device + admin-to-device proximity info
  const proximityInfo = useMemo(() => {
    const located = devices.filter((d) => d.latest_location);
    if (located.length === 0) return null;
    if (!adminPos) {
      const d0 = located[0];
      return {
        device: d0,
        distanceM: null as number | null,
        bearingDeg: null as number | null,
      };
    }
    let best = located[0];
    let bestDist = Infinity;
    for (const d of located) {
      const dist = haversineMeters(adminPos.lat, adminPos.lng, d.latest_location!.lat, d.latest_location!.lng);
      if (dist < bestDist) {
        bestDist = dist;
        best = d;
      }
    }
    const bearing = computeBearingDeg(adminPos.lat, adminPos.lng, best.latest_location!.lat, best.latest_location!.lng);
    return { device: best, distanceM: bestDist, bearingDeg: bearing };
  }, [devices, adminPos]);

  // Render overlays (markers, trails, geofences, proximity vector) WITHOUT ripping user zoom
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
      L.polyline(coords, { color: '#38bdf8', weight: 3.5, opacity: 0.9 }).addTo(group);
      coords.forEach((c) => bounds.push(c));
    }

    // Device markers
    devices.forEach((d) => {
      const loc = d.latest_location;
      if (!loc) return;
      const color = d.lost_mode ? '#ef4444' : d.online ? '#10b981' : '#64748b';
      if (loc.accuracy_m > 0) {
        L.circle([loc.lat, loc.lng], {
          radius: Math.min(loc.accuracy_m, 2000),
          color,
          fillOpacity: 0.1,
          weight: 1,
        }).addTo(group);
      }

      const marker = L.circleMarker([loc.lat, loc.lng], {
        radius: 9,
        fillColor: color,
        color: '#ffffff',
        weight: 2.5,
        fillOpacity: 0.95,
      }).addTo(group);

      marker.bindPopup(
        `<div style="font-size:12px;line-height:1.45">
          <strong>${d.name}</strong><br/>
          Status: ${d.online ? 'Online' : 'Offline'}${d.lost_mode ? ' (LOST MODE)' : ''}<br/>
          Coords: ${loc.lat.toFixed(6)}, ${loc.lng.toFixed(6)}<br/>
          Accuracy: ±${Math.round(loc.accuracy_m)}m<br/>
          Updated: ${formatLastSeen(loc.recorded_at).combined}
        </div>`
      );
      if (onSelectRef.current) {
        marker.on('click', () => onSelectRef.current?.(d.id));
      }
      bounds.push([loc.lat, loc.lng]);
    });

    // Admin live marker & proximity line
    if (adminPos) {
      L.circle([adminPos.lat, adminPos.lng], {
        radius: Math.min(adminPos.accuracy, 500),
        color: '#06b6d4',
        fillColor: '#22d3ee',
        fillOpacity: 0.12,
        weight: 1,
      }).addTo(group);

      L.circleMarker([adminPos.lat, adminPos.lng], {
        radius: 8,
        fillColor: '#06b6d4',
        color: '#ffffff',
        weight: 2.5,
        fillOpacity: 1,
      })
        .bindTooltip('You (Admin Controller)')
        .addTo(group);

      if (proximityInfo?.device.latest_location && proximityInfo.distanceM !== null) {
        const target = proximityInfo.device.latest_location;
        L.polyline(
          [
            [adminPos.lat, adminPos.lng],
            [target.lat, target.lng],
          ],
          { color: '#22d3ee', weight: 2.5, dashArray: '8, 6', opacity: 0.95 }
        )
          .bindTooltip(
            `${formatDistance(proximityInfo.distanceM)} • ${compassLabel(proximityInfo.bearingDeg ?? 0)} (${Math.round(proximityInfo.bearingDeg ?? 0)}°)`
          )
          .addTo(group);
      }
    }

    // ONLY auto-fit once on initial load so user zoom/pan is NEVER hijacked by periodic updates
    if (!hasFittedInitialRef.current && bounds.length > 0) {
      hasFittedInitialRef.current = true;
      if (bounds.length === 1) {
        map.setView(bounds[0], 16);
      } else {
        map.fitBounds(L.latLngBounds(bounds), { padding: [40, 40], maxZoom: 17 });
      }
    } else if (followTarget && devices.length === 1 && devices[0].latest_location) {
      // Smoothly pan WITHOUT altering user's zoom level
      const loc = devices[0].latest_location;
      map.panTo([loc.lat, loc.lng], { animate: true });
    }
  }, [devices, geofences, trail, adminPos, proximityInfo, followTarget]);

  const handleRecenter = () => {
    const map = mapRef.current;
    if (!map) return;
    const pts: L.LatLngExpression[] = [];
    devices.forEach((d) => {
      if (d.latest_location) pts.push([d.latest_location.lat, d.latest_location.lng]);
    });
    if (adminPos) pts.push([adminPos.lat, adminPos.lng]);
    if (pts.length === 1) {
      map.setView(pts[0], Math.max(map.getZoom(), 17), { animate: true });
    } else if (pts.length > 1) {
      map.fitBounds(L.latLngBounds(pts), { padding: [44, 44], maxZoom: 18, animate: true });
    }
  };

  return (
    <div className="space-y-2">
      {/* Map Controls Toolbar */}
      <div className="flex flex-wrap items-center justify-between gap-2 text-xs">
        <div className="flex flex-wrap items-center gap-1 bg-slate-100 dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-lg p-1">
          <Layers className="w-3.5 h-3.5 text-sky-400 mx-1.5" />
          {(Object.keys(MAP_LAYERS) as MapStyleKey[]).map((key) => (
            <button
              key={key}
              type="button"
              onClick={() => setMapStyle(key)}
              className={`px-2.5 py-1 rounded-md text-[11px] font-medium transition ${
                mapStyle === key
                  ? 'bg-sky-600 text-white shadow-sm'
                  : 'text-slate-600 dark:text-slate-300 hover:bg-slate-200 dark:hover:bg-slate-800'
              }`}
            >
              {MAP_LAYERS[key].label}
            </button>
          ))}
        </div>

        <div className="flex flex-wrap items-center gap-1.5">
          <button
            type="button"
            onClick={handleRecenter}
            className="flex items-center gap-1 px-2.5 py-1.5 rounded-lg bg-slate-100 dark:bg-slate-900 border border-slate-200 dark:border-slate-700 hover:border-sky-500 text-[11px] font-medium"
          >
            <Crosshair className="w-3.5 h-3.5 text-sky-400" /> Center
          </button>
          {devices.length === 1 && (
            <button
              type="button"
              onClick={() => setFollowTarget((f) => !f)}
              className={`flex items-center gap-1 px-2.5 py-1.5 rounded-lg border text-[11px] font-medium transition ${
                followTarget
                  ? 'bg-emerald-600 border-emerald-500 text-white'
                  : 'bg-slate-100 dark:bg-slate-900 border-slate-200 dark:border-slate-700 hover:border-emerald-500'
              }`}
            >
              <LocateFixed className="w-3.5 h-3.5" /> {followTarget ? 'Following' : 'Follow'}
            </button>
          )}
          <button
            type="button"
            onClick={() => setTrackingAdmin((t) => !t)}
            className={`flex items-center gap-1 px-2.5 py-1.5 rounded-lg border text-[11px] font-medium transition ${
              trackingAdmin
                ? 'bg-cyan-600 border-cyan-400 text-white'
                : 'bg-slate-100 dark:bg-slate-900 border-slate-200 dark:border-slate-700 hover:border-cyan-500'
            }`}
          >
            <Compass className="w-3.5 h-3.5" /> {trackingAdmin ? 'Proximity ON' : 'My Proximity'}
          </button>
        </div>
      </div>

      {/* Live Proximity HUD Bar */}
      {(trackingAdmin || geoError) && (
        <div className="flex flex-wrap items-center justify-between gap-2 px-3.5 py-2 rounded-xl bg-cyan-950/60 border border-cyan-500/40 text-cyan-200 text-xs">
          {geoError ? (
            <span className="text-amber-300">Proximity GPS: {geoError}</span>
          ) : proximityInfo && proximityInfo.distanceM !== null ? (
            <>
              <div className="flex flex-wrap items-center gap-3">
                <span className="font-semibold text-cyan-300">
                  Target: {proximityInfo.device.name}
                </span>
                <span className="px-2 py-0.5 rounded-full bg-cyan-500/20 font-mono font-bold text-white">
                  {formatDistance(proximityInfo.distanceM)} away
                </span>
                <span className="font-mono text-cyan-300">
                  Bearing: {compassLabel(proximityInfo.bearingDeg ?? 0)} ({Math.round(proximityInfo.bearingDeg ?? 0)}°)
                </span>
              </div>
              {proximityInfo.device.latest_location && (
                <a
                  href={`https://www.google.com/maps/dir/?api=1&destination=${proximityInfo.device.latest_location.lat},${proximityInfo.device.latest_location.lng}&travelmode=driving`}
                  target="_blank"
                  rel="noreferrer"
                  className="flex items-center gap-1 px-2.5 py-1 rounded-lg bg-cyan-600 hover:bg-cyan-500 text-white font-medium"
                >
                  <Navigation className="w-3.5 h-3.5" /> Navigate to Device
                </a>
              )}
            </>
          ) : (
            <span>Acquiring admin GPS position & device coordinates for live proximity...</span>
          )}
        </div>
      )}

      <div
        ref={containerRef}
        style={{ height, width: '100%' }}
        className="border border-slate-200 dark:border-slate-800 rounded-xl overflow-hidden"
      />
    </div>
  );
};
