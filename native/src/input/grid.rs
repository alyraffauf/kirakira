//! Navigation is page-relative. Home centers its last row, game folders keep
//! the columns aligned. The same rules drive input and artwork prefetch.
#[derive(Clone, Copy, Debug)]
pub struct Grid {
    pub columns: i32,
    pub rows: i32,
}

impl Grid {
    pub fn nearest(self, from: i32, line: i32, count: i32) -> i32 {
        let cols = self.columns;
        // The library can shrink between a page gesture and its focus update.
        if count <= 0 || cols <= 0 {
            return 0;
        }
        let from = from.clamp(0, count - 1);
        let line = line.clamp(0, (count - 1) / cols);
        let row_size = |row: i32| (count - row * cols).min(cols);
        let size = row_size(line);
        // When a row has an odd number of missing positions, break ties right.
        let shift = (size - row_size(from / cols) + 1).div_euclid(2);
        line * cols + (from % cols + shift).clamp(0, size - 1)
    }

    /// None asks the host for the next system's size. Only the rare wrap
    /// needs the shelf lookup, which may also choose to wrap in this folder.
    pub fn destination(
        self,
        from: i32,
        count: i32,
        delta: i32,
        centered: bool,
        adjacent: i32,
    ) -> Option<i32> {
        if count <= 0 || self.columns <= 0 || self.rows <= 0 || !(0..count).contains(&from) {
            return Some(0);
        }
        let cols = self.columns;
        let next = from.saturating_add(delta);
        if !matches!(delta, -1 | 1) {
            if !centered || delta.unsigned_abs() != cols as u32 {
                return Some(next.clamp(0, count - 1));
            }
            let line = from / cols + delta / cols;
            if line < 0 || line > (count - 1) / cols {
                return Some(from);
            }
            return Some(self.nearest(from, line, count));
        }
        if (0..count).contains(&next) && next / cols == from / cols {
            return Some(next);
        }
        let capacity = cols.checked_mul(self.rows)?;
        let page = from / capacity + delta;
        let row = from % capacity / cols;
        if page < 0 || page > (count - 1) / capacity {
            return (adjacent > 0).then(|| self.enter(row, delta, adjacent));
        }
        Some(self.edge(page * capacity, row, delta, count))
    }
    /// Preserve the departing row, but measure the page in the arriving grid.
    pub fn enter(self, row: i32, delta: i32, count: i32) -> i32 {
        if count <= 0 {
            return 0;
        }
        let capacity = self.columns * self.rows;
        let start = if delta > 0 {
            0
        } else {
            (count - 1) / capacity * capacity
        };
        self.edge(start, row, delta, count)
    }
    fn edge(self, first: i32, row: i32, delta: i32, len: i32) -> i32 {
        let cols = self.columns;
        let capacity = cols * self.rows;
        let last = first.saturating_add(capacity).min(len) - 1;
        let line = row.min((last - first) / cols);
        let left = first + line * cols;
        if delta > 0 {
            left
        } else {
            left.saturating_add(cols - 1).min(last)
        }
    }
}

pub const MAX_ROWS: usize = 5;

/// Layouts are measured in panel design units, once per profile. Each tuple is
/// columns, rows, face width, column pitch, row pitch, first row center, offset.
/// Width/height changes outside these reference ratios add symmetric margins.
pub fn layout(profile: i32, density: i32, home: bool) -> [f32; 7] {
    // Large, medium and compact. Page capacities never change when focus moves.
    let index = density.clamp(0, 2) as usize;
    let profiles = match (profile, home) {
        (0, true) => [
            [3., 2., 230., 340., 272., 298., 0.],
            [4., 2., 203., 282., 254., 306., 0.],
            [6., 3., 146., 197., 179., 263., 0.],
        ],
        (0, false) => [
            [4., 2., 236., 290., 283., 308., 0.],
            [5., 2., 209., 240., 275., 311., 0.],
            [6., 3., 152., 195., 181., 266., 0.],
        ],
        (1, true) => [
            [4., 2., 260., 377., 326., 330., 0.],
            [5., 2., 233., 318., 291., 357., 0.],
            [9., 4., 136., 194., 171., 250., 0.],
        ],
        (1, false) => [
            [5., 2., 259., 338., 325., 337., 0.],
            [7., 3., 180., 249., 223., 280., 0.],
            [9., 4., 137., 195., 170., 251., 0.],
        ],
        (2, true) => [
            [6., 2., 230., 286., 309., 346., 0.],
            [7., 3., 180., 248., 230., 273., 0.],
            [10., 5., 107., 176., 134., 228., 0.],
        ],
        (2, false) => [
            [6., 3., 181., 278., 223., 278., 0.],
            [8., 4., 138., 218., 170., 249., 0.],
            [10., 5., 107., 176., 134., 228., 0.],
        ],
        // The title illustration takes the left third of a single-screen library.
        (3, _) => [
            [4., 2., 265., 325., 315., 350., 277.],
            [5., 2., 232., 261., 319., 364., 277.],
            [7., 3., 157., 185., 213., 295., 277.],
        ],
        (4, _) => [
            [5., 3., 178., 256., 218., 288., 277.],
            [7., 4., 133., 186., 165., 261., 277.],
            [9., 5., 105., 143., 133., 237., 277.],
        ],
        _ => unreachable!("unknown display profile"),
    };
    profiles[index]
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn no_tile_or_cursor_clips_the_adjacent_row_or_screen() {
        for profile in 0..=4 {
            for density in 0..3 {
                for home in [true, false] {
                    let [cols, rows, size, pitch, step, y, shift] = layout(profile, density, home);
                    assert!(rows <= MAX_ROWS as f32);
                    let (w, h) = if profile == 0 {
                        (1280., 960.)
                    } else {
                        (1920., 1080.)
                    };
                    let radius = size * 0.59;
                    assert!(shift + (cols - 1.) * pitch * 0.5 + radius < w * 0.5);
                    assert!(size * 0.5 + radius < pitch.min(step));
                    assert!(y - radius > 150.);
                    assert!(y + step * (rows - 1.) + radius < h - 175.);
                }
            }
        }
    }

    #[test]
    fn keeps_focus_in_the_library_after_a_rescan() {
        let grid = Grid {
            columns: 5,
            rows: 2,
        };
        assert_eq!(grid.nearest(9, 2, 0), 0);
        assert_eq!(grid.nearest(9, 2, 7), 6);
        assert_eq!(grid.nearest(4, 1, 3), 2);
        assert_eq!(grid.nearest(6, -1, 7), 3);
    }

    #[test]
    fn crosses_systems_only_at_library_edges() {
        let grid = Grid {
            columns: 5,
            rows: 2,
        };
        assert_eq!(grid.destination(9, 14, 1, false, 0), Some(10));
        assert_eq!(grid.destination(13, 14, 1, false, 0), None);
        assert_eq!(grid.destination(5, 14, -1, false, 12), Some(11));
        assert_eq!(grid.destination(3, 6, 5, true, 0), Some(5));
    }
}
