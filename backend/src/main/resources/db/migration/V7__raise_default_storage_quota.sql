UPDATE workspace_storage_quotas
SET quota_limit_bytes = 5368709120
WHERE is_custom = false
  AND quota_limit_bytes = 1073741824;
