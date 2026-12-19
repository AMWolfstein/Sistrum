# Design: deterministic busy window

Gate the command under test (e.g. a CompletableDeferred in the scripted repository/service save) so `busy` stays true until the guard assertions finish, then release and continue. Keep every existing assertion. Prove by mutation and by 50 loaded runs.
