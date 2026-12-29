# Spacing in Luna

How far apart things are, on every screen. Read it before adding or changing a screen.

The values live in [`Theme.kt`](app/src/main/java/app/luna/player/Theme.kt) as `Space` and `Corner`. Use those, never a number. [`SpacingTest`](app/src/test/java/app/luna/player/SpacingTest.kt) fails the build's tests if a gap, padding or corner has a loose number.

## The grid

Everything sits on a grid of 4 dp. On a phone there is one column with **20 dp free on each side**. Titles, covers, cards, search bars and the mini player all start on that same line, and end on the same line on the right.

```
|<-20->|  Liked                      (>) (x) |<-20->|
|      |  ( Search your likes              ) |      |
|      |  [cover] 12 Title             ⋮     |      |
```

Library uses columns of at least 150 dp with 12 dp between them, so wider screens get more columns, not wider covers. Bars and controls stop growing at 560 dp.

## Gaps

| Name | Size | Use it |
| --- | --- | --- |
| `Space.tiny` | 4 | Between a title and the artist under it |
| `Space.small` | 8 | Between chips, buttons and shortcuts. Above and below a row in a list |
| `Space.medium` | 12 | Between a cover and its text. Between cards. Inside a card. Under a section title |
| `Space.large` | 16 | Between different parts of one block, such as a search bar and the list under it |
| `Space.edge` | 20 | From the side of the screen to anything on it |
| `Space.wide` | 24 | Between rows of cards. After the last thing on a page |
| `Space.section` | 32 | Above a section title |

**The closer two things belong together, the smaller the gap.** A section title has 32 above it and 12 below it, so it clearly belongs to what follows. If two gaps next to each other look the same but mean different things, one is wrong.

## Line up what people see

An icon button is 48 dp wide so a finger can hit it, but its icon is only 24, with 12 free on each side. Line up the icon, not the button: give the row `Space.small` at that end, because 8 + 12 = 20. Text buttons work the same way. A button with a visible background lines up by its background.

## Corners

| Name | Size | Use it |
| --- | --- | --- |
| `Corner.small` | 8 | Covers in rows, and covers inside a card |
| `Corner.medium` | 12 | Covers in a grid or shelf, shortcuts |
| `Corner.large` | 20 | Cards, panels and big covers |
| `CircleShape` | | Chips, search bars, round buttons, artists |

Something inside a card is less round than the card, by the card's padding: 20 - 12 = 8. Otherwise the gap looks thicker in the corners.

## Sizes

- Anything people tap is at least 48 dp each way. `IconAction` already is.
- Icons are 24 dp, unless they are the main control.
- Covers in list rows are `ROW_COVER`, 56 dp. With `Space.small` above and below, a row is 72 high.

## Scrolling and the system bars

- Lists end with `LocalDock.current` of padding, so the last row can scroll clear of the mini player.
- Pages start below the status bar with `statusBarsPadding()`. Only the big player runs behind it.

## When a rule doesn't fit

Write `// off grid:` and the reason on the line, or the line above, and the test lets it through. An outline 3 dp thick is a good reason. "It looked better" means the rule is wrong, so change it here and in `Theme.kt` instead, for every screen.

`MixEditor.kt` and `PlaylistMix.kt` don't follow this yet. They are being rebuilt, and should be taken off the test's list when they do.

## Before you call a screen done

1. Does everything start 20 from the left and end 20 from the right?
2. Is the gap inside each group smaller than the gap around it?
3. Can everything be tapped at 48 dp?
4. Does it hold up at 320 dp wide, on its side, and with a very long title?
