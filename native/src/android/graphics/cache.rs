//! The last frame on each display owns its working set. The remainder of
//! the texture budget keeps recently visited pages and predictive artwork.
use super::{Bitmap, Shader};
use crate::{
    library::browser::Browser,
    ui::{Image, Size, preload::Plan},
};
use indexmap::{IndexMap, IndexSet};
use jni::{Env, objects::Global};
use std::collections::HashMap;

pub const FOREGROUND_BYTES: usize = 16 * 1024 * 1024;
pub const TRIM_BYTES: usize = 8 * 1024 * 1024;
pub const BACKGROUND_BYTES: usize = 4 * 1024 * 1024;
const MAX_ITEMS: usize = 1024;
const MAX_DECODERS: usize = 3;

pub struct Texture {
    pub bitmap: Global<Bitmap<'static>>,
    pub shader: Option<Global<Shader<'static>>>,
    pub size: Size,
    pub(in crate::android) bytes: usize,
}
impl Texture {
    pub(super) fn recycle(self, env: &mut Env) {
        // Drop shader before recycling its backing bitmap.
        drop(self.shader);
        if let Ok(false) = self.bitmap.is_recycled(env) {
            let _ = self.bitmap.recycle(env);
        }
        if env.exception_check() {
            env.exception_clear();
        }
    }
}
struct Item {
    texture: Option<Texture>,
    seen: [u64; 2],
}
impl Item {
    fn bytes(&self) -> usize {
        self.texture.as_ref().map_or(0, |t| t.bytes)
    }
}
pub struct Cache {
    items: IndexMap<Image, Item>,
    needed: [IndexSet<Image>; 2],
    slot: usize,
    frames: [u64; 2],
    preview: IndexSet<Image>,
    plan: Option<Plan>,
    // Invalidated jobs keep their slot until the worker actually returns.
    loading: HashMap<u64, Option<Image>>,
    generation: u64,
    used: usize,
    budget: usize,
    retired: Vec<Texture>,
    // Tracks image availability changes per display so cached RenderNodes know when to re-record.
    display_epoch: [u64; 2],
}
impl Cache {
    pub fn new(budget: usize) -> Self {
        Self {
            items: IndexMap::new(),
            needed: Default::default(),
            slot: 0,
            frames: [1; 2],
            preview: IndexSet::new(),
            plan: None,
            loading: HashMap::new(),
            generation: 0,
            used: 0,
            budget,
            retired: Vec::new(),
            display_epoch: [0; 2],
        }
    }
    pub fn display_epoch(&self, slot: usize) -> u64 {
        self.display_epoch[slot]
    }
    pub fn peek(&self, image: &Image) -> Option<&Texture> {
        self.items.get(image)?.texture.as_ref()
    }
    pub fn resolved(&self, image: &Image) -> bool {
        self.items.contains_key(image)
    }
    pub fn begin_overlay(&mut self, slot: usize, retained: &[Image]) {
        self.slot = slot;
        self.touch(slot, retained);
    }
    pub fn get(&mut self, image: &Image) -> Option<&Texture> {
        if let Some(item) = self.items.get_mut(image) {
            item.seen[self.slot] = self.frames[self.slot];
            return item.texture.as_ref();
        }
        self.needed[self.slot].insert(image.clone());
        None
    }
    pub fn get_mut(&mut self, image: &Image) -> Option<&mut Texture> {
        if let Some(item) = self.items.get_mut(image) {
            item.seen[self.slot] = self.frames[self.slot];
            return item.texture.as_mut();
        }
        self.needed[self.slot].insert(image.clone());
        None
    }
    /// Retain images referenced by a replayed RenderNode so eviction cannot recycle them.
    pub fn touch(&mut self, slot: usize, images: &[Image]) {
        let frame = self.frames[slot];
        for image in images {
            if let Some(item) = self.items.get_mut(image) {
                item.seen[slot] = frame;
            } else {
                self.needed[slot].insert(image.clone());
            }
        }
    }
    pub fn failed(&self, image: &Image) -> bool {
        self.items.get(image).is_some_and(|t| t.texture.is_none())
    }
    pub fn begin_frame(&mut self, slot: usize) {
        self.slot = slot;
        self.frames[slot] = self.frames[0].max(self.frames[1]) + 1;
        self.needed[slot].clear();
    }
    pub fn prepare(&mut self, plan: Option<Plan>, b: &Browser) {
        if self.plan != plan {
            self.plan = plan;
            self.preview.clear();
            if let Some(p) = plan {
                self.preview.extend(p.images(b));
            }
        }
    }
    pub fn next(&mut self) -> Option<(u64, Image)> {
        // A short queue bounds work left behind a fast swipe.
        if self.loading.len() >= MAX_DECODERS {
            return None;
        }
        let visible = self
            .needed
            .iter()
            .flatten()
            .find(|k| !self.loading.values().any(|v| v.as_ref() == Some(*k)));
        let image = if let Some(image) = visible {
            self.preview.shift_remove(image);
            image.clone()
        } else {
            if !self.loading.is_empty() || self.used >= self.budget {
                return None;
            }
            loop {
                let image = self.preview.shift_remove_index(0)?;
                if !self.items.contains_key(&image) {
                    break image;
                }
            }
        };
        self.generation = self.generation.wrapping_add(1);
        self.loading.insert(self.generation, Some(image.clone()));
        Some((self.generation, image))
    }
    pub fn rejected(&mut self, generation: u64) {
        self.loading.remove(&generation);
    }
    pub fn finish_frame(&mut self) {
        self.prune(self.budget);
    }
    pub fn put(
        &mut self,
        generation: u64,
        image: Image,
        texture: Option<Texture>,
    ) -> Option<[bool; 2]> {
        if self.loading.remove(&generation).flatten().as_ref() != Some(&image) {
            if let Some(tex) = texture {
                self.retired.push(tex);
            }
            return None;
        }
        let redraw = self
            .needed
            .each_mut()
            .map(|pending| pending.shift_remove(&image));
        for (slot, needed) in redraw.into_iter().enumerate() {
            if needed {
                self.display_epoch[slot] = self.display_epoch[slot].wrapping_add(1);
            }
        }
        // A speculative result may have become visible while it was decoding.
        let seen = std::array::from_fn(|i| {
            if redraw[i] {
                self.frames[i]
            } else {
                self.frames[i] - 1
            }
        });
        let item = Item { texture, seen };
        self.used += item.bytes();
        if let Some(old) = self.items.insert(image, item) {
            self.used -= old.bytes();
            if let Some(tex) = old.texture {
                self.retired.push(tex);
            }
        }
        self.prune(self.budget);
        Some(redraw)
    }
    pub fn prune(&mut self, budget: usize) {
        if budget != 0 && self.used <= budget && self.items.len() <= MAX_ITEMS {
            return;
        }
        let pinned = |item: &Item| item.seen[0] == self.frames[0] || item.seen[1] == self.frames[1];
        if budget == 0 {
            self.items.retain(|_, item| {
                if pinned(item) {
                    return true;
                }
                self.used -= item.bytes();
                self.retired.extend(item.texture.take());
                false
            });
            return;
        }
        let candidates = self
            .items
            .values()
            .enumerate()
            .filter(|(_, item)| !pinned(item))
            .map(|(index, item)| (item.seen[0].max(item.seen[1]), index));
        // An insertion at capacity usually needs just one eviction.
        let Some((_, oldest)) = candidates.clone().min_by_key(|&(age, _)| age) else {
            return;
        };
        if self.items.len() <= MAX_ITEMS + 1 && self.used - self.items[oldest].bytes() <= budget {
            let (_, item) = self.items.swap_remove_index(oldest).unwrap();
            self.used -= item.bytes();
            self.retired.extend(item.texture);
            return;
        }
        let mut candidates: Vec<_> = candidates.collect();
        candidates.sort_unstable();
        let mut count = self.items.len();
        let mut evict = vec![false; count];
        for (_, index) in candidates {
            if self.used <= budget && count <= MAX_ITEMS {
                break;
            }
            self.used -= self.items[index].bytes();
            count -= 1;
            evict[index] = true;
        }
        for (index, remove) in evict.into_iter().enumerate().rev() {
            if remove {
                let (_, item) = self.items.swap_remove_index(index).unwrap();
                self.retired.extend(item.texture);
            }
        }
    }
    fn bump_epochs(&mut self) {
        self.display_epoch[0] = self.display_epoch[0].wrapping_add(1);
        self.display_epoch[1] = self.display_epoch[1].wrapping_add(1);
    }
    pub fn forget(&mut self, path: &std::path::Path) {
        let keep = |image: &Image| match image {
            Image::File(p, _) | Image::Alpha(p, _) | Image::Cover(p, _) | Image::Blur(p) => {
                p != path
            }
            _ => true,
        };
        for request in self.loading.values_mut() {
            if request.as_ref().is_some_and(|image| !keep(image)) {
                *request = None;
            }
        }
        for pending in &mut self.needed {
            pending.retain(keep);
        }
        self.preview.retain(keep);
        let mut i = 0;
        let mut removed = false;
        while i < self.items.len() {
            if keep(self.items.get_index(i).unwrap().0) {
                i += 1;
            } else if let Some((_, item)) = self.items.swap_remove_index(i) {
                self.used -= item.bytes();
                if let Some(tex) = item.texture {
                    self.retired.push(tex);
                }
                removed = true;
            }
        }
        if removed {
            self.bump_epochs();
        }
    }
    fn clear_keeping(&mut self, keep: impl Fn(&Image) -> bool) {
        self.plan = None;
        self.preview.clear();
        self.begin_frame(1);
        self.begin_frame(0);
        for request in self.loading.values_mut() {
            *request = None;
        }
        let mut i = 0;
        while i < self.items.len() {
            if keep(self.items.get_index(i).unwrap().0) {
                i += 1;
            } else if let Some((_, item)) = self.items.swap_remove_index(i) {
                self.used -= item.bytes();
                if let Some(tex) = item.texture {
                    self.retired.push(tex);
                }
            }
        }
        self.bump_epochs();
    }
    pub fn clear(&mut self) {
        self.clear_keeping(|k| {
            matches!(k, Image::Glyph(_) | Image::Portrait(_) | Image::Surface(_))
        });
    }
    /// Release frame pins and cancel pending decodes before applying a temporary
    /// background budget, preserving LRU timestamps for fast hot returns.
    pub fn release_background(&mut self, budget: usize) {
        self.plan = None;
        self.preview.clear();
        self.begin_frame(1);
        self.begin_frame(0);
        for request in self.loading.values_mut() {
            *request = None;
        }
        self.prune(budget);
    }
    /// Release covers, heroes, portraits and wallpapers while stopped while
    /// keeping small glyphs, surfaces and half-res backdrops ready for fast hot return.
    pub fn clear_background(&mut self) {
        self.clear_keeping(|k| {
            matches!(
                k,
                Image::Glyph(_) | Image::Backdrop { .. } | Image::Surface(_)
            )
        });
    }
    /// Release everything except tiny glyphs under OS background memory trim.
    pub fn clear_background_aggressive(&mut self) {
        self.clear_keeping(|k| matches!(k, Image::Glyph(_)));
    }
    pub fn clear_all(&mut self, env: &mut Env) {
        self.clear_keeping(|_| false);
        self.recycle_retired(env);
    }
    pub fn has_retired(&self) -> bool {
        !self.retired.is_empty()
    }
    pub fn recycle_retired(&mut self, env: &mut Env) {
        for texture in self.retired.drain(..) {
            texture.recycle(env);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn bulk_trim_evicts_oldest_first_and_zero_budget_keeps_only_pinned_entries() {
        let mut cache = Cache::new(1024);
        let image = |i| Image::File("art".into(), i);
        cache.frames = [2000, 2001];
        for i in (0..1028u16).rev() {
            cache.items.insert(
                image(i),
                Item {
                    texture: None,
                    seen: [u64::from(i), 0],
                },
            );
        }
        cache.touch(0, &[image(0)]);
        cache.touch(1, &[image(2)]);
        cache.finish_frame();
        assert_eq!(cache.items.len(), MAX_ITEMS);
        for i in [1, 3, 4, 5] {
            assert!(!cache.resolved(&image(i)));
        }
        assert!(cache.resolved(&image(6)));
        cache.prune(0);
        assert_eq!(cache.items.len(), 2);
        assert!(cache.resolved(&image(0)) && cache.resolved(&image(2)));
        cache.release_background(0);
        assert!(cache.items.is_empty());
    }

    #[test]
    fn an_exhausted_budget_only_dispatches_visible_work() {
        let mut cache = Cache::new(0);
        let image = Image::Cover("next.png".into(), 192);
        cache.preview.insert(image.clone());
        assert!(cache.next().is_none());
        cache.get(&image);
        assert_eq!(cache.next().unwrap().1, image);
    }
    #[test]
    fn only_visible_requests_are_dispatched_and_a_replacement_wins() {
        let mut c = Cache::new(1024);
        let cover = Image::Cover("new.png".into(), 192);
        c.get(&Image::Cover("previous.png".into(), 192));
        c.begin_frame(0);
        for _ in 0..5 {
            c.get(&cover);
        }
        let (old, key) = c.next().unwrap();
        assert_eq!(key, cover);
        assert!(c.next().is_none());
        c.forget("new.png".as_ref());
        c.get(&cover);
        let (current, key) = c.next().unwrap();
        assert_eq!(c.put(old, key.clone(), None), None);
        assert!(!c.failed(&key));
        assert_eq!(c.put(current, key.clone(), None), Some([true, false]));
        assert!(c.failed(&key));
        c.clear();
        assert!(!c.failed(&key));
    }
    #[test]
    fn visible_images_take_priority_over_speculative_loads() {
        let mut c = Cache::new(1024);
        let a = Image::Cover("a".into(), 192);
        let b = Image::Cover("b".into(), 192);
        let d = Image::Cover("d".into(), 192);
        let d_alpha = Image::Alpha("d".into(), 256);
        c.preview.extend([a.clone(), b.clone(), d, d_alpha]);
        c.get(&b);
        let (gen_id, visible) = c.next().unwrap();
        assert_eq!(visible, b);
        assert!(c.next().is_none());
        assert_eq!(c.put(gen_id, visible, None), Some([true, false]));
        let (gen_id, future) = c.next().unwrap();
        assert_eq!(future, a);
        assert!(c.next().is_none());
        c.get(&a);
        c.forget("d".as_ref());
        assert_eq!(c.put(gen_id, future, None), Some([true, false]));
        assert!(c.next().is_none());
    }
    #[test]
    fn completion_targets_only_displays_still_waiting_for_the_image() {
        let mut c = Cache::new(1024);
        let shared = Image::Cover("shared".into(), 192);
        let upper = Image::Cover("top".into(), 256);
        let future = Image::Cover("next".into(), 192);
        c.begin_frame(0);
        c.get(&upper);
        c.get(&shared);
        c.begin_frame(1);
        c.get(&shared);
        c.preview.insert(future.clone());
        let (a, first) = c.next().unwrap();
        let (b, second) = c.next().unwrap();
        assert_eq!(first, upper);
        assert_eq!(second, shared);
        assert_eq!(c.put(b, second, None), Some([true, true]));
        c.begin_frame(0);
        assert_eq!(c.put(a, first, None), Some([false, false]));
        let (v, key) = c.next().unwrap();
        assert_eq!(key, future);
        assert_eq!(c.put(v, key, None), Some([false, false]));
        assert!(c.next().is_none());
    }
    #[test]
    fn hiding_the_window_cancels_the_queue_and_rejects_late_artwork() {
        let mut c = Cache::new(1024);
        c.get(&Image::Cover("current".into(), 192));
        let (old, key) = c.next().unwrap();
        c.begin_frame(1);
        c.get(&Image::File("banner".into(), 1536));
        c.preview.insert(Image::Cover("next".into(), 192));
        c.clear();
        assert!(c.next().is_none());
        c.begin_frame(1);
        c.get(&key);
        let (latest, same) = c.next().unwrap();
        assert_eq!(key, same);
        assert_eq!(c.put(old, key, None), None);
        assert_eq!(c.put(latest, same, None), Some([false, true]));
    }
    #[test]
    fn both_visible_frames_survive_eviction_and_a_vacated_slot_can_be_reclaimed() {
        let mut c = Cache::new(1024);
        // Use negative entries to exercise the count limit without Android bitmaps.
        let image = |i| Image::File("test".into(), i);
        for slot in 0..2 {
            c.begin_frame(slot);
            c.get(&image(slot as u16));
            let (id, key) = c.next().unwrap();
            c.put(id, key, None);
        }
        // Slot 0 keeps drawing while slot 1 is static.
        for _ in 0..2 {
            c.begin_frame(0);
            c.get(&image(0));
        }
        c.preview.extend((2..1026).map(image));
        while let Some((id, key)) = c.next() {
            c.put(id, key, None);
        }
        assert_eq!(c.items.len(), 1024);
        assert!(c.failed(&image(0)) && c.failed(&image(1)));
        c.begin_frame(1);
        c.get(&image(1026));
        let (id, key) = c.next().unwrap();
        c.put(id, key, None);
        assert!(c.failed(&image(0)) && !c.failed(&image(1)));
        assert!(c.peek(&image(1100)).is_none());
        assert!(c.next().is_none());
    }
    #[test]
    fn invalidating_artwork_does_not_free_a_busy_decoder() {
        let mut cache = Cache::new(1024);
        let image = Image::Cover("cover.png".into(), 320);
        let mut pending = Vec::new();
        for _ in 0..3 {
            cache.get(&image);
            pending.push(cache.next().unwrap());
            cache.clear();
        }
        cache.get(&image);
        assert!(cache.next().is_none());
        let (id, old) = pending.pop().unwrap();
        assert!(cache.put(id, old, None).is_none());
        let (latest, key) = cache.next().unwrap();
        cache.forget("cover.png".as_ref());
        cache.get(&image);
        assert!(cache.next().is_none());
        assert!(cache.put(latest, key, None).is_none());
        assert_eq!(cache.next().unwrap().1, image);
    }
    #[test]
    fn a_cache_hit_frame_releases_an_overflow_from_the_last_visible_frame() {
        let mut cache = Cache::new(1024);
        // Negative results count toward the entry limit without a platform bitmap.
        let image = |i| Image::File("art".into(), i);
        for i in 0..1025 {
            cache.get(&image(i));
            let (id, key) = cache.next().unwrap();
            cache.put(id, key, None);
        }
        assert_eq!(cache.items.len(), 1025);
        cache.begin_frame(0);
        for i in 1..1025 {
            cache.get(&image(i));
        }
        cache.finish_frame();
        assert!(!cache.failed(&image(0)));
        assert!(cache.failed(&image(1)));
    }

    #[test]
    fn worker_backlog_is_bounded() {
        let mut c = Cache::new(1024);
        for i in 1..40 {
            c.get(&Image::File("art".into(), i));
        }
        let first: Vec<_> = std::iter::from_fn(|| c.next()).collect();
        assert_eq!(first.len(), 3);
        for (version, image) in first {
            assert_eq!(c.put(version, image, None), Some([true, false]));
        }
        assert!(c.next().is_some());
    }

    #[test]
    fn touched_layer_images_survive_eviction_and_background_clear_tiers() {
        let mut c = Cache::new(1024);
        let retained = Image::Cover("layer.png".into(), 192);
        let glyph = Image::Glyph("heart-fill".into());
        let backdrop = Image::Backdrop {
            width: 640,
            height: 480,
            theme: "light",
            top: false,
        };
        let surface =
            Image::Surface(crate::artwork::material::Surface::Folder { tint: 0xff000000 });
        let cover = Image::Cover("evict.png".into(), 192);
        let missing = Image::Cover("missing.png".into(), 192);

        // Seed cache on slot 1 and verify display_epoch increments only for the waiting slot.
        c.begin_frame(1);
        let epoch0 = c.display_epoch(0);
        let epoch1 = c.display_epoch(1);
        for img in [&retained, &glyph, &backdrop, &surface, &cover] {
            c.get(img);
            let (id, key) = c.next().unwrap();
            assert_eq!(c.put(id, key, None), Some([false, true]));
        }
        assert_eq!(c.display_epoch(0), epoch0);
        assert_eq!(c.display_epoch(1), epoch1 + 5);

        // Advance frame on slot 1 and touch only `retained` + `missing`.
        c.begin_frame(1);
        c.touch(1, &[retained.clone(), missing.clone()]);
        assert_eq!(c.next().unwrap().1, missing);

        // Flood cache past 1024 entries on slot 0; touched `retained` must survive eviction.
        c.begin_frame(0);
        for i in 0..1026u16 {
            let filler = Image::File("fill".into(), i);
            c.get(&filler);
            let (id, key) = c.next().unwrap();
            c.put(id, key, None);
        }
        assert!(c.failed(&retained));

        // Background clear keeps glyphs, backdrops and surfaces, dropping covers.
        let before_clear = (c.display_epoch(0), c.display_epoch(1));
        c.begin_frame(1);
        for img in [&glyph, &backdrop, &surface, &cover] {
            if !c.failed(img) {
                c.get(img);
                let (id, key) = c.next().unwrap();
                c.put(id, key, None);
            }
        }
        c.clear_background();
        assert!(c.display_epoch(0) > before_clear.0 && c.display_epoch(1) > before_clear.1);
        assert!(c.failed(&glyph) && c.failed(&backdrop) && c.failed(&surface));
        assert!(!c.failed(&cover));

        // Aggressive trim keeps only glyphs.
        c.clear_background_aggressive();
        assert!(c.failed(&glyph));
        assert!(!c.failed(&backdrop) && !c.failed(&surface));

        // begin_overlay targets the specified slot without clearing existing pending needs,
        // and resolved() treats cached failures as settled dependencies.
        let overlay_art = Image::Cover("overlay.png".into(), 192);
        c.begin_frame(0);
        c.get(&cover);
        c.begin_frame(1);
        c.begin_overlay(1, &[]);
        c.get(&overlay_art);
        assert!(!c.resolved(&overlay_art));
        let (id0, k0) = c.next().unwrap();
        assert_eq!(k0, cover);
        let (id1, k1) = c.next().unwrap();
        assert_eq!(k1, overlay_art);
        assert_eq!(c.put(id1, k1, None), Some([false, true]));
        assert!(c.resolved(&overlay_art));
        assert_eq!(c.put(id0, k0, None), Some([true, false]));

        // release_background cancels pending loads and allows pruning past pinned frames.
        c.get(&missing);
        let (stale_id, stale_key) = c.next().unwrap();
        c.release_background(0);
        assert!(c.next().is_none());
        assert_eq!(c.put(stale_id, stale_key, None), None);
    }
}
