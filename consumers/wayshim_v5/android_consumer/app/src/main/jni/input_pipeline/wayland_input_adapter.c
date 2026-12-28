#include "input_pipeline.h"
#include "native_consumer_internal.h"

static bool default_snapshot_epoch(struct consumer_state *s,
                                   bool *out_attached,
                                   uint64_t *out_epoch)
{
    if (!s || !out_attached || !out_epoch)
        return false;
    consumer_state_snapshot_epoch_locked(s, out_attached, out_epoch);
    return true;
}

void ip_adapter_default_ops(ip_adapter_ops_t *out)
{
    if (!out)
        return;
    out->acquire = consumer_state_acquire;
    out->release = consumer_state_release;
    out->snapshot_epoch = default_snapshot_epoch;
    out->post_input_if_epoch = consumer_state_post_input_if_epoch;
}

bool ip_adapter_post_locked(const ip_adapter_ops_t *ops,
                            struct consumer_state *s,
                            uint64_t expected_epoch,
                            const wc_input_event_t *ev)
{
    if (!ops || !ops->post_input_if_epoch || !s || !ev)
        return false;
    return ops->post_input_if_epoch(s, expected_epoch, ev);
}
