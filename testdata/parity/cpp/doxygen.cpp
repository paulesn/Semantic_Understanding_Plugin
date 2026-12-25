// Copyright 2024 Example Corp.
// SPDX-License-Identifier: MIT
namespace audio {

/**
 * @brief Mixes two buffers into one.
 *
 * Samples are clipped to the valid range, i.e. <tt>-1 &lt;= x</tt>, see \ref Channel.
 * @param[in]  left   First buffer
 * @param[in]  right  Second buffer, which must have
 *                    the same length as @p left
 * @param[out] out - Receives the result
 * @return Number of clipped samples
 * @throws std::length_error if the lengths differ
 *
 * @note Not thread-safe.
 */
int mix(const float* left, const float* right, float* out) {
    return left && right && out ? 0 : -1;
}

/// \brief Converts decibels to a linear \c gain factor.
///
/// \tparam T Floating point type
/// \code
/// float gain = to_gain(-6.0f);
/// \endcode
template <typename T>
T to_gain(T decibels) {
    return decibels / T(20);
}

//! Holds the state of one channel
//! between two callbacks
struct Channel {
    //! Whether the channel is silent
    bool muted = false;

    /*! Resets the peak meter. */
    void reset() {
        peak = 0;
    }

    /** @returns The highest level since the last reset */
    float level() const {
        return peak;
    }

    float peak = 0; ///< Highest absolute sample
    // cppcheck-suppress unusedFunction
    void clear() {
        muted = true;
    }
};

/* Fades out over a number of frames. */
void fade(Channel& channel, int frames) {
    channel.peak /= frames;
}

////////////////////////////////////////
// Output
////////////////////////////////////////

// Sends the samples to the device
// NOLINTNEXTLINE(readability-identifier-naming)
void Flush(Channel& channel) {
    channel.reset();
}

/// @param channel Channel to restore
void restore(Channel& channel) {
    channel.muted = false;
}

}  // namespace audio
