// In the Appine guest the store is a normal Linux filesystem, so DSH can use its
// ordinary atomic publish path. This preload keeps no Android-specific hard-link
// rewriting and does not block child_process spawning inside the guest.
'use strict'
