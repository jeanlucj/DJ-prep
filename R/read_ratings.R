# Read DJ Prep data into R.
#
# Either from a CSV exported in the app (My ratings → Export CSV),
# or straight from the Google Sheet if you set up sheet sync.
#
# All four ratings are on 0–100:
#   speed       slow (0)        → fast (100)
#   intensity   mellow (0)      → intense (100)
#   windup      wind down (0)   → wind up (100)
#   transition  bad (0)         → good (100); NA when you pressed NA
# The transition is from prev_* to this track. prev_source says where prev came from:
#   "spotify" (Spotify play history), "last_rated" (Spotify had none, so your last rated song), "none".
# prev_gap_s is the estimated gap in seconds between prev ending and this track starting;
# a large gap suggests a skipped song is missing in between.

library(readr)
library(dplyr)

read_dj_ratings <- function(path = NULL, sheet_url = NULL) {
  if (!is.null(sheet_url)) {
    # install.packages("googlesheets4"); you'll be asked to sign in to Google once.
    raw <- googlesheets4::read_sheet(sheet_url, sheet = "ratings", col_types = "c")
  } else {
    raw <- read_csv(path, col_types = cols(.default = col_character()))
  }
  raw |>
    mutate(
      rated_at = as.POSIXct(rated_at, format = "%Y-%m-%dT%H:%M:%OSZ", tz = "UTC"),
      across(c(speed, intensity, windup, transition, duration_ms, progress_ms, prev_gap_s), as.numeric),
      transition_adjacent = prev_source == "spotify" & abs(prev_gap_s) <= 90
    )
}

# Example use:
# r <- read_dj_ratings("dj-prep-ratings-2026-12-09.csv")
#
# # One row per track: mean ratings and how many times rated
# per_track <- r |>
#   group_by(track_id, title, artists) |>
#   summarise(n = n(), across(c(speed, intensity, windup), mean), .groups = "drop")
#
# # Transitions you're confident were back-to-back
# trans <- r |> filter(!is.na(transition), transition_adjacent) |>
#   select(prev_title, title, transition)
#
# # Repeatability of your own ratings (tracks rated more than once)
# # install.packages("lme4")
# rep <- r |> group_by(track_id) |> filter(n() > 1) |> ungroup()
# m <- lme4::lmer(speed ~ 1 + (1 | track_id), data = rep)
# vc <- as.data.frame(lme4::VarCorr(m))
# vc$vcov[1] / sum(vc$vcov)   # intraclass correlation for speed
#
# # Speed vs intensity map, coloured by wind up
# library(ggplot2)
# ggplot(per_track, aes(speed, intensity, colour = windup)) + geom_point(aes(size = n)) +
#   scale_colour_gradient2(low = "steelblue", mid = "grey70", high = "firebrick", midpoint = 50) +
#   labs(x = "Speed (0 = slow)", y = "Intensity (0 = mellow)", colour = "Wind up")
