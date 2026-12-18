-- ARGV: action, source, transferId, amount, observed epoch, tail threshold, low water, now
local key = KEYS[1]
local action, src, id, amount = ARGV[1], ARGV[2], ARGV[3], tonumber(ARGV[4])
local dst = tostring(1 - tonumber(src))
local function get(field) return redis.call('HGET', key, field) end
local owner = get('transferId')
local epoch = get('epoch')
if epoch then epoch = epoch..(get('transferFence') or '') end
local available = tonumber(get('stock:'..src))
local other = tonumber(get('stock:'..dst))
local function eligible()
    return epoch and get('disabled') ~= '1' and available and other
        and available > other and other <= tonumber(ARGV[7])
end

if action == 'plan' then
    if owner or not eligible() then return '0|'..(epoch or '') end
    local n = math.floor((available - other) / 2)
    if available + other <= tonumber(ARGV[6]) then
        local waiting = redis.call('ZCOUNT', key..':wait:'..dst, '('..ARGV[8], '+inf')
        n = math.min(available, math.max(0, waiting - other))
    end
    return tostring(n)..'|'..epoch
end

if action == 'freeze' then
    if owner == id then return '1' end
    if owner or not eligible() or epoch ~= ARGV[5] or amount <= 0 or available < amount
        or tonumber(get('stock') or '-1') < amount then return '0' end
    redis.call('HINCRBY', key, 'stock:'..src, -amount)
    redis.call('HINCRBY', key, 'stock', -amount)
    redis.call('HSET', key, 'frozen:'..src, amount, 'transferId', id, 'stockRevision', id)
    return '1'
end

-- Cancellation must fence a delayed freeze, including cancellation before the first freeze.
if action ~= 'confirm' and action ~= 'cancel' then return redis.error_reply('invalid action') end
if owner == id then
    if tonumber(get('frozen:'..src)) ~= amount then return redis.error_reply('freeze mismatch') end
    local bucket = action == 'confirm' and dst or src
    redis.call('HINCRBY', key, 'stock:'..bucket, amount)
    redis.call('HINCRBY', key, 'stock', amount)
    redis.call('HDEL', key, 'transferId')
    redis.call('HSET', key, 'frozen:'..src, 0, 'stockRevision', id..':settled', 'transferFence', id..':settled')
elseif not owner and epoch and action == 'cancel' then
    redis.call('HSET', key, 'transferFence', ARGV[9] or (id..':cancelled'))
end
return '1'
