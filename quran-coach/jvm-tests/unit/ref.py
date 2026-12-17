import numpy as np, librosa
sr=16000; n=22137  # deliberately not a multiple of 160
rng=np.random.default_rng(0)
t=np.arange(n)/sr
x=(0.3*np.sin(2*np.pi*220*t)+0.2*np.sin(2*np.pi*1370*t*(1+0.2*t))+0.05*rng.standard_normal(n)).astype(np.float32)
x.tofile('sig.f32')
N_FFT,HOP=400,160
win=(0.5-0.5*np.cos(2*np.pi*np.arange(N_FFT)/N_FFT)).astype(np.float32)
xp=np.pad(x,(N_FFT//2,N_FFT//2),mode='reflect')
nfr=1+(len(xp)-N_FFT)//HOP
fr=np.stack([xp[i*HOP:i*HOP+N_FFT]*win for i in range(nfr)])
mag=np.abs(np.fft.rfft(fr,axis=1))**2          # [frames,201]
mag=mag[:-1].T                                   # drop last frame -> [201,T]
filt=librosa.filters.mel(sr=sr,n_fft=N_FFT,n_mels=80)  # slaney
mel=filt@mag
lg=np.log10(np.maximum(mel,1e-10))
lg=np.maximum(lg,lg.max()-8.0)
lg=(lg+4.0)/4.0
T=lg.shape[1]; T-=T%2
lg[:,:T].astype(np.float32).tofile('ref_mel.f32')
print('ref frames',T, 'samples',n)
