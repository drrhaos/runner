# Accessibility

Runner should be usable by every runner, including those who use a screen reader, a large font or
the app mostly by ear during a run. This page says what works today, what does not yet, and how to
tell us about a barrier.

## Supported environments

- Android 8.0 (API 26) and newer
- English and Russian
- Light and dark theme, following the system
- The Android screen reader (TalkBack) and the system font and display size settings

## What we do

- **Screen reader.** Workout detail tiles are read as one phrase with their name and value
  ("Average pace …", "Distance …"), not as separate numbers. Every chart has a spoken summary
  ("Pace chart: average …, best …, worst …"); laps are read row by row.
  Heart rate zones are named in words, not by colour only. Changes during a workout (an interval
  target, a new record) are announced.
- **Text size.** Tile captions are 12 sp and the workout details keep their layout at a 200 % font.
- **Contrast.** Chart lines have at least 3:1 contrast against their card, in both themes; texts
  use the theme's colours.
- **Not by sight alone.** Voice coaching speaks the distance, pace, heart rate and interval cues
  during a run, so the screen can stay in a pocket. A setting's explanation is shown on touch and
  hold, and greyed-out rows still explain why.

## Known limitations

- **The map** shows the track for sighted users only. The distance, pace and elevation it shows are
  also in the tiles and charts, which the screen reader reads.
- **Charts** are summarised as a whole; single points of a chart cannot be explored one by one yet.
- **Switch and keyboard access** have not been tested systematically.
- **Large fonts** are checked on the workout details; other screens may cut or wrap text at 200 %.

## Reporting a barrier

Open an issue with the [Accessibility barrier](https://github.com/drrhaos/runner/issues/new?template=accessibility.yml)
template, in English or Russian. Say which screen, what you could not do, and what you use (screen
reader, font size, switch access). We treat a barrier that stops someone from recording or reviewing
a run as a bug, not as a feature request.
