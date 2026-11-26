"use client";
import { motion } from "framer-motion";
import { MotionRoot } from "@/components/motion";

/** Route transition for the host app. Opacity only: a transform here would re-anchor every
 *  position:fixed child (editor, docks, sheets) to this wrapper instead of the screen. */
export default function Template({ children }: { children: React.ReactNode }) {
  return (
    <MotionRoot>
      <motion.div initial={{ opacity: 0 }} animate={{ opacity: 1 }} transition={{ duration: 0.35 }}>{children}</motion.div>
    </MotionRoot>
  );
}
