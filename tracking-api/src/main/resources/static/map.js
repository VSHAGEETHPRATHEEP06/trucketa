// Live map: draws every active route on load, then moves trucks and marks stops as updates arrive over
// Server-Sent Events, with what the customer of each stop has been told. Route data is only ever written as text
// (textContent, text-node tooltips), never as HTML.

const COLORS = { truck: '#1f6feb', offRoute: '#b5541c', path: '#9aa5b1' };
// Stop markers by arrival state (ADR 0009). AT_STOP and DEPARTED are visits confirmed by a dwell; AT_STOP draws a
// ring around the truck that is parked there.
const STOP_STYLES = {
  EN_ROUTE: { radius: 5, color: '#7b8794', weight: 1, fillColor: '#7b8794', fillOpacity: 0.9 },
  APPROACHING: { radius: 6, color: '#1f6feb', weight: 2, fillColor: '#7b8794', fillOpacity: 0.9 },
  AT_STOP: { radius: 12, color: '#2d6a4f', weight: 3, fillColor: '#2d6a4f', fillOpacity: 0.2 },
  DEPARTED: { radius: 5, color: '#2d6a4f', weight: 1, fillColor: '#2d6a4f', fillOpacity: 0.9 },
};
const REMOVE_COMPLETED_AFTER_MS = 15000;

const map = L.map('map', { zoomControl: true }).setView([6.9271, 79.8612], 12);
L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
  maxZoom: 19,
  attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors',
}).addTo(map);

// routeId -> { plan, progress, stops: Map(stopId -> status), told: Map(stopId -> last message), layers, row }
const routes = new Map();
const list = document.getElementById('routes');
const statusLine = document.getElementById('status');
const empty = document.getElementById('empty');

function upsert(plan, progress, stops = [], notifications = []) {
  const id = (plan ?? progress).routeId;
  let entry = routes.get(id);
  if (!entry) {
    entry = { plan: null, progress: null, stops: new Map(), told: new Map(), layers: null, row: createRow(id) };
    routes.set(id, entry);
  }
  if (plan && !entry.plan) {
    entry.plan = plan;
    drawPlan(entry);
  }
  if (progress && isNewer(progress, entry.progress)) {
    entry.progress = progress;
    drawProgress(entry);
  }
  stops.forEach(status => applyStop(entry, status));
  notifications.forEach(notification => applyNotification(entry, notification));
  renderRow(entry);
  empty.hidden = routes.size > 0;
}

function isNewer(next, current) {
  return !current || new Date(next.deviceTime) > new Date(current.deviceTime);
}

// Updates can arrive out of order, so an older status never replaces a newer one.
function applyStop(entry, status) {
  const current = entry.stops.get(status.stopId);
  if (current && new Date(status.updatedAt) < new Date(current.updatedAt)) return;
  entry.stops.set(status.stopId, status);
  styleStop(entry, status.stopId);
}

// What the customer of a stop was told last (ADR 0018). A copy, or an older message arriving late, changes nothing.
function applyNotification(entry, notification) {
  const current = entry.told.get(notification.stopId);
  if (current && current.sequence >= notification.sequence) return;
  entry.told.set(notification.stopId, notification);
  styleStop(entry, notification.stopId);
}

function drawPlan(entry) {
  const { plan } = entry;
  const points = [[plan.depot.lat, plan.depot.lon], ...plan.stops.map(s => [s.lat, s.lon])];
  if (plan.returnsToDepot) points.push([plan.depot.lat, plan.depot.lon]);
  const path = L.polyline(points, { color: COLORS.path, weight: 2, dashArray: '4 6' }).addTo(map);
  const stops = new Map(plan.stops.map(s => [s.stopId,
    L.circleMarker([s.lat, s.lon], STOP_STYLES.EN_ROUTE).bindTooltip(text(s.stopId)).addTo(map)]));
  entry.layers = { path, stops, truck: entry.layers?.truck ?? null }; // keep a truck drawn before the plan arrived
  entry.layers.truck?.bringToFront();
  plan.stops.forEach(s => styleStop(entry, s.stopId)); // statuses that arrived before the plan
}

function styleStop(entry, stopId) {
  const marker = entry.layers?.stops.get(stopId);
  if (!marker) return;
  const status = entry.stops.get(stopId);
  marker.setStyle(STOP_STYLES[status?.state] ?? STOP_STYLES.EN_ROUTE);
  marker.setTooltipContent(text(stopLabel(stopId, status) + toldLabel(entry.told.get(stopId))));
}

function stopLabel(stopId, status) {
  switch (status?.state) {
    case 'APPROACHING': return `${stopId} · truck approaching`;
    case 'AT_STOP': return `${stopId} · truck here since ${clock(status.arrivedAt)}`;
    case 'DEPARTED': return status.arrivedAt
      ? `${stopId} · visited ${clock(status.arrivedAt)}–${clock(status.departedAt)}`
      : `${stopId} · visited, left ${clock(status.departedAt)}`;
    default: return stopId;
  }
}

function toldLabel(told) {
  return told ? ` · customer told ${toldText(told)}` : '';
}

function toldText(told) {
  return told.kind === 'ARRIVED' ? 'of the arrival' : `${clock(told.windowStart)}–${clock(told.windowEnd)}`;
}

function drawProgress(entry) {
  const p = entry.progress;
  if (!entry.layers) entry.layers = { path: null, stops: new Map(), truck: null };
  const color = p.offRoute ? COLORS.offRoute : COLORS.truck;
  if (!entry.layers.truck) {
    entry.layers.truck = L.circleMarker([p.lat, p.lon], { radius: 8, color: '#fff', weight: 2, fillColor: color, fillOpacity: 1 })
      .bindTooltip(text(p.truckId)).addTo(map);
  } else {
    entry.layers.truck.setLatLng([p.lat, p.lon]).setStyle({ fillColor: color });
  }
  if (p.status === 'COMPLETED') setTimeout(() => remove(p.routeId), REMOVE_COMPLETED_AFTER_MS);
}

function remove(id) {
  const entry = routes.get(id);
  if (!entry) return;
  if (entry.layers) {
    entry.layers.path?.remove();
    entry.layers.truck?.remove();
    entry.layers.stops.forEach(m => m.remove());
  }
  entry.row.remove();
  routes.delete(id);
  empty.hidden = routes.size > 0;
}

function createRow(id) {
  const row = document.createElement('li');
  row.innerHTML = '<div class="title"><span class="id"></span><span class="badge"></span></div>'
    + '<div class="next"></div><div class="told"></div><div class="meta"></div>';
  row.querySelector('.id').textContent = id;
  row.addEventListener('click', () => {
    const p = routes.get(id)?.progress;
    if (p) map.setView([p.lat, p.lon], 14);
  });
  list.appendChild(row);
  return row;
}

function renderRow(entry) {
  const p = entry.progress;
  const badge = entry.row.querySelector('.badge');
  const next = entry.row.querySelector('.next');
  const told = entry.row.querySelector('.told');
  const meta = entry.row.querySelector('.meta');
  told.textContent = '';
  if (!p) {
    badge.textContent = 'planned';
    next.textContent = `${entry.plan?.stops.length ?? 0} stops, waiting for the first fix`;
    meta.textContent = entry.plan?.truckId ?? '';
    return;
  }
  badge.textContent = p.status === 'COMPLETED' ? 'completed' : p.offRoute ? 'off route' : 'on route';
  badge.classList.toggle('warn', p.offRoute);
  const statuses = [...entry.stops.values()];
  const here = statuses.find(s => s.state === 'AT_STOP');
  const visited = statuses.filter(s => s.state === 'AT_STOP' || s.state === 'DEPARTED').length;
  const upcoming = p.stops.find(s => !s.passed);
  if (p.status === 'COMPLETED') {
    next.textContent = 'Back at the depot';
  } else if (here) {
    next.textContent = `At ${here.stopId} since ${clock(here.arrivedAt)}`;
  } else if (!upcoming) {
    next.textContent = 'All stops done, returning to the depot';
  } else if (upcoming.historyEta) {
    // From travel-time history: the better ETA (ADR 0015), in its delivery window once windows are calibrated
    // (ADR 0017). The naive ETA stays alongside, for comparison.
    const eta = `${clock(upcoming.historyEta)}, ${fromNow(upcoming.historyEta)}`;
    const when = upcoming.windowStart && upcoming.windowEnd
      ? `between ${clock(upcoming.windowStart)} and ${clock(upcoming.windowEnd)} (likely ${eta})`
      : `at ${clock(upcoming.historyEta)} (${fromNow(upcoming.historyEta)})`;
    next.textContent = `Next: ${upcoming.stopId} ${when}` + (upcoming.eta ? ` · naive ETA ${clock(upcoming.eta)}` : '');
  } else if (!upcoming.eta) {
    next.textContent = `Next: ${upcoming.stopId}, ETA once the truck is moving`;
  } else {
    next.textContent = `Next: ${upcoming.stopId} at ${clock(upcoming.eta)} (${fromNow(upcoming.eta)})`;
  }
  // The stop the truck is at or heading for, as its customer was told it; the sequence counts every message.
  const focus = here?.stopId ?? (p.status === 'COMPLETED' ? null : upcoming?.stopId);
  const last = focus ? entry.told.get(focus) : null;
  const sent = [...entry.told.values()].reduce((total, n) => total + n.sequence, 0);
  if (last) told.textContent = `Customer of ${focus} told ${toldText(last)}`;
  if (sent) told.textContent += `${last ? ' · ' : ''}${sent} message${sent === 1 ? '' : 's'} sent on this route`;
  meta.textContent = `${p.truckId} · ${visited}/${p.stops.length} stops visited · `
    + `${(p.distanceAlongM / 1000).toFixed(1)} of ${(p.routeLengthM / 1000).toFixed(1)} km · `
    + `${Math.round(p.speedEstimateMps * 3.6)} km/h`;
}

// A tooltip from a text node: Leaflet would insert a string as HTML.
function text(value) {
  const span = document.createElement('span');
  span.textContent = value;
  return span;
}

function clock(iso) {
  return new Date(iso).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
}

function fromNow(iso) {
  const minutes = Math.round((new Date(iso) - Date.now()) / 60000);
  return minutes <= 0 ? 'due now' : `in ${minutes} min`;
}

async function fetchRoute(id) {
  const response = await fetch(`/v1/routes/${encodeURIComponent(id)}`);
  return response.ok ? response.json() : null;
}

// Current state of every route still under way. Merges into what is drawn, so it is safe to call again.
async function load() {
  const response = await fetch('/v1/routes');
  if (!response.ok) throw new Error(`HTTP ${response.status}`);
  const active = await response.json();
  active.filter(r => r.progress?.status !== 'COMPLETED' || routes.has((r.plan ?? r.progress).routeId))
    .forEach(r => upsert(r.plan, r.progress, r.stops, r.notifications));
  empty.hidden = routes.size > 0;
}

function fitToRoutes() {
  const all = L.latLngBounds();
  routes.forEach(e => { if (e.layers?.path) all.extend(e.layers.path.getBounds()); });
  if (all.isValid()) map.fitBounds(all, { padding: [20, 20] });
}

function listen() {
  const source = new EventSource('/v1/stream');
  let missedUpdates = false;
  source.onopen = () => {
    statusLine.textContent = 'Live';
    // Updates sent while disconnected are gone; the current state covers them (a route that finished, say).
    if (missedUpdates) load().catch(() => {});
    missedUpdates = false;
  };
  source.onerror = () => { statusLine.textContent = 'Reconnecting…'; missedUpdates = true; };
  source.addEventListener('progress', async event => {
    const progress = JSON.parse(event.data);
    if (!routes.has(progress.routeId)) {
      const route = await fetchRoute(progress.routeId);
      upsert(route?.plan ?? null, progress, route?.stops ?? [], route?.notifications ?? []);
    } else {
      upsert(null, progress);
    }
  });
  source.addEventListener('stop', async event => {
    const status = JSON.parse(event.data);
    const entry = routes.get(status.routeId);
    if (entry) {
      applyStop(entry, status);
      renderRow(entry);
      return;
    }
    const route = await fetchRoute(status.routeId);
    if (route && route.progress?.status !== 'COMPLETED') {
      upsert(route.plan, route.progress, route.stops, route.notifications);
    }
  });
  source.addEventListener('notification', async event => {
    const notification = JSON.parse(event.data);
    const entry = routes.get(notification.routeId);
    if (entry) {
      applyNotification(entry, notification);
      renderRow(entry);
      return;
    }
    const route = await fetchRoute(notification.routeId);
    if (route && route.progress?.status !== 'COMPLETED') {
      upsert(route.plan, route.progress, route.stops, route.notifications);
    }
  });
}

setInterval(() => routes.forEach(renderRow), 30000);
load().then(fitToRoutes).then(listen)
  .catch(error => { statusLine.textContent = `Could not load routes: ${error.message}`; });
