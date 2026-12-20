package com.skcraft.launcher.model.modpack;

import com.skcraft.launcher.install.Installer;
import com.skcraft.launcher.install.packed.PackedObjectHandle;
import com.skcraft.launcher.model.minecraft.Side;
import lombok.Data;
import lombok.NonNull;

import java.io.File;
import java.net.MalformedURLException;
import java.net.URL;

import static com.skcraft.launcher.LauncherUtils.concat;

@Data
public class DownloadableFile {
	private String name;
	private String hash;
	private String location;
	private Side side;
	private int size;

	public LocalFile download(@NonNull Installer installer, Manifest manifest) throws MalformedURLException {
		PackedObject packed = manifest.findPackedObject(hash);
		if (packed != null) {
			// The handle's reference is never released, so the file stays where it is
			PackedObjectHandle handle = installer.getDownloader().downloadPacked(
					manifest.getPacksUrl(), hash, packed, name);
			return new LocalFile(handle.getFile(), name);
		}

		URL url = concat(manifest.getObjectsUrl(), getLocation());

		File local = installer.getDownloader().download(url, hash, size, name);
		return new LocalFile(local, name);
	}

	@Data
	public static class LocalFile {
		private final File location;
		private final String name;
	}
}
