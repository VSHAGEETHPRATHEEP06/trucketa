-- Stores and publishes a batch of progress updates in one call (ADR 0021), each unless Redis already holds the
-- same or newer progress for its route, by device time. The updates are applied in order, so of two updates for
-- one route in a batch, the second counts only if it is newer than the first. Run by RouteStore.saveProgress.
--
-- KEYS: the route index, then for each update its route's progress key and device-time key
-- ARGV: the retention in ms and the time now in epoch ms, then for each update its route id, device time in
--       epoch ms, JSON and live channel
-- Returns one number per update: 1 if it was stored and published, 0 if it was not newer.

local retention, now = ARGV[1], ARGV[2]
local published = {}
for i = 1, (#KEYS - 1) / 2 do
    local progressKey, timeKey = KEYS[2 * i], KEYS[2 * i + 1]
    local routeId, deviceTime, body, channel = ARGV[4 * i - 1], ARGV[4 * i], ARGV[4 * i + 1], ARGV[4 * i + 2]
    local stored = redis.call('GET', timeKey)
    if stored and tonumber(stored) >= tonumber(deviceTime) then
        published[i] = 0
    else
        redis.call('SET', progressKey, body, 'PX', retention)
        redis.call('SET', timeKey, deviceTime, 'PX', retention)
        redis.call('ZADD', KEYS[1], now, routeId)
        redis.call('PUBLISH', channel, body)
        published[i] = 1
    end
end
return published
