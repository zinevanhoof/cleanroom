import { ref } from "vue"

// The app shell renders one AppHeader for every page that has one (route meta `header`), so it stays mounted
// across navigation. Pages change how it looks through this state instead of rendering their own.
const wide = ref(false)

export function useAppHeader() {
  return {
    /** Spans the whole window instead of the centered column, e.g. above the dataset viewer. */
    wide,
  }
}
