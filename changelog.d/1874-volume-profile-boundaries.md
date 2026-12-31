### Fixed

- **Volume profile index boundaries (#1874)**: `VolumeProfileIndicator` reads a bar at `Integer.MAX_VALUE` once instead of wrapping to a negative index, throws `IndexOutOfBoundsException` for any index beyond the end of a nonempty series whatever the input indicators, and treats `Integer.MIN_VALUE` like every other non-positive look-back (full history, no extra unstable bars).
